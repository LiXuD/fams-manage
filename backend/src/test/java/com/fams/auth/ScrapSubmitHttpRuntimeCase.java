package com.fams.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fams.auth.RepairHttpRuntimeCase.Session;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;

@SpringBootTest(
        classes = {HandoverHttpTest.TestApplication.class, ScrapSubmitHttpRuntimeCase.AttachmentFixtures.class},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.profiles.active=fams-product",
            "spring.flyway.locations=classpath:db/migration/d6_04",
            "fams.security.idempotency-hmac-key=test-idempotency-hmac-key-0123456789abcdef",
            "fams.security.employee-phone-key=test-phone-key-0123456789abcdef-extra"
        })
@EnabledIfSystemProperty(named = "d6.22.scrap.submit.runtime", matches = "true")
class ScrapSubmitHttpRuntimeCase {
    private static final String INPUT = """
            {"assetId":"951020","assetVersion":0,"reason":"不能继续使用",
             "observedCondition":"原机损坏","proposedDisposition":"等待批准并交回处置"}
            """;
    private final RepairHttpRuntimeCase fixture = new RepairHttpRuntimeCase();
    private final HttpClient http = HttpClient.newHttpClient();

    private static final java.util.concurrent.atomic.AtomicReference<com.fams.attachment.MalwareScanner.Result> SCAN =
            new java.util.concurrent.atomic.AtomicReference<>(com.fams.attachment.MalwareScanner.Result.CLEAN);
    private static final java.util.concurrent.atomic.AtomicReference<Runnable> DURING_SCAN =
            new java.util.concurrent.atomic.AtomicReference<>();

    @org.springframework.boot.test.context.TestConfiguration
    static class AttachmentFixtures {
        @org.springframework.context.annotation.Bean
        @org.springframework.context.annotation.Primary
        com.fams.attachment.MalwareScanner scrapScanner() {
            return input -> {
                org.junit.jupiter.api.Assertions.assertFalse(org.springframework.transaction.support
                        .TransactionSynchronizationManager.isActualTransactionActive());
                var hook = DURING_SCAN.getAndSet(null);
                if (hook != null) {
                    hook.run();
                }
                return SCAN.get();
            };
        }
    }

    @Autowired JdbcTemplate db;
    @Autowired MiniSessionService miniSessions;
    @Value("${local.server.port}") int port;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        RepairHttpRuntimeCase.database(registry);
    }

    @BeforeEach
    void seed() throws Exception {
        fixture.db = db;
        fixture.port = port;
        fixture.miniSessions = miniSessions;
        fixture.seed();
        SCAN.set(com.fams.attachment.MalwareScanner.Result.CLEAN);
        DURING_SCAN.set(null);
    }

    @AfterEach
    void cleanup() throws Exception {
        SCAN.set(com.fams.attachment.MalwareScanner.Result.CLEAN);
        DURING_SCAN.set(null);
        db.execute("DROP TRIGGER IF EXISTS owned_scrap_audit_failure");
        db.update("DELETE FROM fams_attachment WHERE business_type IN ('SCRAP','SCRAP_DISPOSITION')"
                + " AND uploader_account_id BETWEEN 951001 AND 951010");
        db.update("DELETE FROM fams_attachment_scope WHERE business_type IN ('SCRAP','SCRAP_DISPOSITION')"
                + " AND business_id IN (SELECT id FROM fams_scrap_request WHERE asset_id=951020)");
        db.update("DELETE FROM fams_account_authorization WHERE account_id BETWEEN 951001 AND 951010");
        String requests = " IN (SELECT id FROM fams_scrap_request WHERE asset_id BETWEEN 951020 AND 951023)";
        db.update("DELETE FROM fams_todo WHERE business_type='SCRAP' AND business_id" + requests);
        db.update("DELETE FROM fams_scrap_correction WHERE request_id" + requests);
        db.update("DELETE FROM fams_scrap_reversal WHERE request_id" + requests);
        db.update("DELETE FROM fams_scrap_recovery WHERE request_id" + requests);
        db.update("DELETE FROM fams_scrap_disposition WHERE request_id" + requests);
        db.update("DELETE FROM fams_scrap_event WHERE request_id" + requests);
        db.update("DELETE FROM fams_scrap_receipt WHERE scrap_request_id" + requests);
        db.update("DELETE FROM fams_scrap_request WHERE asset_id BETWEEN 951020 AND 951023");
        db.update("DELETE t FROM fams_todo t JOIN fams_asset_return r ON t.business_id=r.id"
                + " WHERE t.business_type='ASSET_RETURN' AND r.asset_id IN (951020,951022)");
        db.update("DELETE FROM fams_asset_return WHERE asset_id IN (951020,951022)");
        db.update("DELETE FROM fams_idempotency_record WHERE actor_account_id IN (951006,951007)");
        fixture.cleanup();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"asset-returns", "scrap-requests"})
    void departmentDelegateCanSubmitOnlyForLocalCustody(String action) throws Exception {
        var json = new tools.jackson.databind.ObjectMapper();
        db.update("UPDATE fams_asset SET using_organization_id=951099 WHERE id=951021");
        db.update("UPDATE fams_account_role SET role_code='DEPARTMENT_ASSET_MANAGER' WHERE account_id IN (951006,951007)");
        String local = fixture.departmentMiniToken(951006);
        String foreign = fixture.departmentMiniToken(951007);
        String route = "/api/v1/mini/" + action;
        boolean scrap = action.equals("scrap-requests");
        String picker = route + (scrap ? "/eligible" : "/eligible-assets") + "?assetId=";
        var department = fixture.departmentMiniRead(local, "/api/v1/mini/department-assets?scope=DEPARTMENT");
        assertEquals(200, department.statusCode(), department.body());
        var rows = json.readTree(department.body()).path("items");
        assertEquals(2, rows.size());
        assertEquals("951022", rows.get(0).path("id").asText());
        assertEquals("951020", rows.get(1).path("id").asText());
        for (String asset : List.of("951020", "951022")) {
            var choice = fixture.departmentMiniRead(local, picker + asset);
            assertEquals(200, choice.statusCode(), choice.body());
            assertEquals(asset, json.readTree(choice.body()).path("items").get(0).path("id").asText());
            var outside = fixture.departmentMiniRead(foreign, picker + asset);
            assertEquals(200, outside.statusCode(), outside.body());
            assertEquals(0, json.readTree(outside.body()).path("total").asInt(-1));
            String body = scrap ? INPUT.replace("951020", asset)
                    : """
                      {"assetId":"%s","assetVersion":0,"reason":"部门代办退库"}
                      """.formatted(asset);
            var denied = departmentSubmit(foreign, route, body);
            assertEquals(403, denied.statusCode(), denied.body());
            var submitted = departmentSubmit(local, route, body);
            assertEquals(200, submitted.statusCode(), submitted.body());
            String id = json.readTree(submitted.body()).path("id").asText();
            String path = route + "/" + id;
            assertEquals(200, fixture.departmentMiniRead(local, path).statusCode());
            assertEquals(404, fixture.departmentMiniRead(foreign, path).statusCode());
        }
        assertEquals(951005L, db.queryForObject("SELECT department_responsible_employee_id FROM fams_asset"
                + " WHERE id=951022", Long.class));
        assertEquals(951002L, db.queryForObject("SELECT responsible_employee_id FROM fams_asset WHERE id=951020", Long.class));
    }

    @Test
    void departmentDelegateNeedsSeparatePermissionForActualScrapEvidence() throws Exception {
        db.update("UPDATE fams_account_role SET role_code='DEPARTMENT_ASSET_MANAGER' WHERE account_id=951006");
        String token = fixture.departmentMiniToken(951006);
        String route = "/api/v1/mini/scrap-requests";
        var submitted = departmentSubmit(token, route, INPUT);
        assertEquals(200, submitted.statusCode(), submitted.body());
        var json = new tools.jackson.databind.ObjectMapper();
        String id = json.readTree(submitted.body()).path("id").asText();
        var uploaded = upload(fixture.login(6), id, "request", 0, UUID.randomUUID().toString());
        assertEquals(200, uploaded.statusCode(), uploaded.body());
        String object = json.readTree(uploaded.body()).path("objectId").asText();
        assertTrue(!object.isBlank());
        String path = route + "/" + id;
        var detail = fixture.departmentMiniRead(token, path);
        assertEquals(200, detail.statusCode(), detail.body());
        assertTrue(!detail.body().contains(object));
        String evidence = path + "/attachments/request";
        assertEquals(403, fixture.departmentMiniRead(token, evidence).statusCode());
        grantField(951006, "DEPARTMENT_ASSET_MANAGER");
        var granted = fixture.departmentMiniRead(token, evidence);
        assertEquals(200, granted.statusCode(), granted.body());
        assertTrue(granted.body().contains(object));
        db.update("DELETE FROM fams_account_field_permission WHERE authorization_id=951006");
        assertEquals(403, fixture.departmentMiniRead(token, evidence).statusCode());
    }

    private HttpResponse<String> departmentSubmit(String token, String route, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + route))
                .header("X-FAMS-Mini-Session", token).header("Content-Type", "application/json")
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void auditorReadsOnlyCurrentlyGrantedScrapOrganizations() throws Exception {
        var json = new tools.jackson.databind.ObjectMapper();
        var submitted = submit(fixture.employee, UUID.randomUUID().toString(), INPUT);
        assertEquals(200, submitted.statusCode(), submitted.body());
        String id = json.readTree(submitted.body()).path("id").asText();
        var outside = submit(fixture.admin, UUID.randomUUID().toString(), INPUT.replace("951020", "951023"));
        assertEquals(200, outside.statusCode(), outside.body());
        String outsideId = json.readTree(outside.body()).path("id").asText();
        db.update("UPDATE fams_asset SET owning_organization_id=951099 WHERE id=951023");
        db.update("UPDATE fams_account_role SET role_code='AUDIT_READ_ONLY' WHERE account_id=951007");
        var login = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/auth/login"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(
                        java.util.Map.of("username", "rep7", "password", RepairHttpRuntimeCase.PASSWORD))))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, login.statusCode(), login.body());
        var auditor = new Session(login.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0],
                json.readTree(login.body()).path("csrfToken").asText());
        assertEquals(404, get(auditor, "/" + id).statusCode());
        db.update("""
                INSERT INTO fams_account_authorization (id,account_id,role_code,generation_no,authorization_status,
                    change_reason,created_at)
                VALUES (951007,951007,'AUDIT_READ_ONLY',1,'ACTIVE','audit fixture',NOW(3))
                """);
        db.update("INSERT INTO fams_account_data_scope (id,authorization_id,scope_type)"
                + " VALUES (951007,951007,'SPECIFIED_ORGANIZATIONS')");
        db.update("INSERT INTO fams_account_scope_organization (data_scope_id,organization_id,"
                + "organization_version_at_grant) VALUES (951007,951000,0)");
        var list = get(auditor, "?pageSize=1");
        assertEquals(200, list.statusCode(), list.body());
        var page = json.readTree(list.body());
        assertEquals(1, page.path("total").asInt());
        assertEquals(id, page.path("items").get(0).path("id").asText());
        var detail = get(auditor, "/" + id);
        assertEquals(200, detail.statusCode(), detail.body());
        assertTrue(json.readTree(detail.body()).path("actions").valueStream().noneMatch(action -> action.asBoolean()));
        assertEquals(404, get(auditor, "/" + outsideId).statusCode());
        assertEquals(403, get(auditor, "/" + id + "/attachments/request").statusCode());
        assertEquals(403, submit(auditor, UUID.randomUUID().toString(), INPUT).statusCode());
        db.update("UPDATE fams_account_authorization SET superseded_at=NOW(3) WHERE id=951007");
        assertEquals(404, get(auditor, "/" + id).statusCode());
    }

    @Test
    void malformedIdempotencyKeysAreRejectedBeforeAnyScrapWrite() throws Exception {
        String malformed = "invalid-uuid-key";
        var json = new tools.jackson.databind.ObjectMapper();
        var before = db.queryForMap("SELECT * FROM fams_asset WHERE id=951020");
        var pc = submit(fixture.employee, malformed, INPUT);
        assertEquals(400, pc.statusCode(), pc.body());
        assertEquals("INVALID_REQUEST", json.readTree(pc.body()).path("code").asText());

        var identity = new MiniWechatIdentityPort.Identity("owned-scrap-uuid", "employee");
        db.update("INSERT INTO fams_mini_binding(account_id,identity_hash,created_at) VALUES (?,?,NOW(3))",
                951002L, miniSessions.identityHash(identity));
        var session = miniSessions.start(identity, UUID.randomUUID());
        var nativeRequest = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/api/v1/mini/scrap-requests"))
                .header("Content-Type", "application/json")
                .header("X-FAMS-Mini-Session", session.sessionToken())
                .header("Idempotency-Key", malformed)
                .POST(HttpRequest.BodyPublishers.ofString(INPUT)).build();
        var mini = http.send(nativeRequest, HttpResponse.BodyHandlers.ofString());
        assertEquals(400, mini.statusCode(), mini.body());
        assertEquals("INVALID_REQUEST", json.readTree(mini.body()).path("code").asText());
        assertEquals(before, db.queryForMap("SELECT * FROM fams_asset WHERE id=951020"));
        assertEquals(0L, db.queryForObject("SELECT COUNT(*) FROM fams_scrap_request", Long.class));
        assertEquals(0L, db.queryForObject("SELECT COUNT(*) FROM fams_scrap_receipt", Long.class));

        String id = scrapId();
        var attachment = upload(fixture.employee, id, "request", 0, malformed);
        assertEquals(400, attachment.statusCode(), attachment.body());
        assertEquals("SCRAP_ATTACHMENT_INVALID", json.readTree(attachment.body()).path("code").asText());
        assertEquals(0L, db.queryForObject(
                "SELECT COUNT(*) FROM fams_attachment WHERE business_type='SCRAP'", Long.class));
    }

    @Test
    void employeeSubmissionIsAtomicAndOriginalReceiptSurvivesAssetFreeze() throws Exception {
        String key = UUID.randomUUID().toString();
        var before = db.queryForMap("SELECT * FROM fams_asset WHERE id=951020");
        var originalSnapshot = db.queryForMap("""
                SELECT id,asset_code,name,serial_number,lifecycle_status,exception_status,card_stage,
                       custody_type,storage_warehouse_id,current_location_id,using_organization_id,
                       responsible_employee_id,department_responsible_employee_id,version
                FROM fams_asset WHERE id=951020
                """);
        assertEquals(403, submit(fixture.other, key, INPUT).statusCode());
        assertEquals(400, submit(fixture.employee, key, INPUT.replace("\"assetVersion\":0,", "")).statusCode());
        db.execute("CREATE TRIGGER owned_scrap_audit_failure BEFORE INSERT ON fams_audit_event"
                + " FOR EACH ROW BEGIN IF NEW.action='SCRAP_SUBMITTED' THEN SIGNAL"
                + " SQLSTATE '45000' SET MESSAGE_TEXT='owned scrap audit failure'; END IF; END");
        try {
            assertEquals(500, submit(fixture.employee, key, INPUT).statusCode());
            assertEquals(before, db.queryForMap("SELECT * FROM fams_asset WHERE id=951020"));
            assertEquals(0L, db.queryForObject(
                    "SELECT COUNT(*) FROM fams_asset_business_lock WHERE asset_id=951020", Long.class));
            assertEquals(0L, db.queryForObject(
                    "SELECT COUNT(*) FROM fams_scrap_request WHERE asset_id=951020", Long.class));
        } finally {
            db.execute("DROP TRIGGER owned_scrap_audit_failure");
        }
        var first = submit(fixture.employee, key, INPUT);
        assertEquals(200, first.statusCode(), first.body());
        assertEquals(new tools.jackson.databind.ObjectMapper().writeValueAsString(originalSnapshot),
                db.queryForObject("SELECT source_snapshot_json FROM fams_scrap_request WHERE asset_id=951020",
                        String.class));
        assertEquals(first.body(), submit(fixture.employee, key, INPUT).body());
        assertEquals(409, submit(fixture.employee, key, INPUT.replace("原机损坏", "情况有变化")).statusCode());
        assertEquals("PENDING_SCRAP", db.queryForObject(
                "SELECT lifecycle_status FROM fams_asset WHERE id=951020", String.class));
        assertEquals(before.get("responsible_employee_id"), db.queryForObject(
                "SELECT responsible_employee_id FROM fams_asset WHERE id=951020", Long.class));
        assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM fams_asset_business_lock"
                + " WHERE asset_id=951020 AND business_type='SCRAP' AND released_at IS NULL", Long.class));
        assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM fams_todo WHERE business_type='SCRAP'"
                + " AND todo_type='APPROVAL' AND todo_status='OPEN'", Long.class));
    }

    @Test
    void approvalKeepsFrozenStateAndOnlyOneWarehouseCanClaim() throws Exception {
        var json = new tools.jackson.databind.ObjectMapper();
        var submission = submit(fixture.employee, UUID.randomUUID().toString(), INPUT);
        assertEquals(200, submission.statusCode(), submission.body());
        var submitted = json.readTree(submission.body());
        String id = submitted.path("id").asText();
        var secondAdmin = secondAssetAdmin();
        var pending = scrapWorkbenchItem(fixture.admin, "approvals", "PENDING", id).orElseThrow();
        assertEquals("PENDING_ADMIN_DECISION", pending.path("status").asText());
        assertEquals(pending, scrapWorkbenchItem(secondAdmin, "approvals", "PENDING", id).orElseThrow());
        assertEquals(200, get(secondAdmin, "/" + id).statusCode());
        assertEquals(403, scrapWorkbench(fixture.warehouse, "approvals", "PENDING").statusCode());
        assertEquals(403, scrapWorkbench(fixture.admin, "execution", "ALL").statusCode());
        assertTrue(scrapWorkbenchItem(fixture.warehouse, "execution", "ALL", id).isEmpty());

        String decision = "{\"assetVersion\":1,\"lockVersion\":0,\"result\":\"APPROVE\","
                + "\"reason\":\"已核对实物状态与报废依据\",\"approvedDisposition\":\"待处置保管\"}";
        String key = UUID.randomUUID().toString();
        assertEquals(403, write(fixture.employee, id, "decision", 0, key, decision).statusCode());
        var approved = write(fixture.admin, id, "decision", 0, key, decision);
        assertEquals(200, approved.statusCode(), approved.body());
        assertEquals(approved.body(), write(fixture.admin, id, "decision", 0, key, decision).body());
        assertEquals(409, write(secondAdmin, id, "decision", 0, UUID.randomUUID().toString(), decision).statusCode());
        assertTrue(scrapWorkbenchItem(secondAdmin, "approvals", "PENDING", id).isEmpty());
        assertEquals("WAITING_WAREHOUSE_CLAIM", scrapWorkbenchItem(secondAdmin, "approvals", "PROCESSING", id)
                .orElseThrow().path("status").asText());
        var unclaimed = scrapWorkbenchItem(fixture.warehouse, "execution", "UNCLAIMED", id).orElseThrow();
        assertEquals("CLAIM", unclaimed.path("action").asText());
        assertTrue(unclaimed.path("processorAccountId").isNull());
        assertEquals(unclaimed, scrapWorkbenchItem(fixture.otherWarehouse, "execution", "UNCLAIMED", id).orElseThrow());
        assertEquals("PENDING_SCRAP", db.queryForObject(
                "SELECT lifecycle_status FROM fams_asset WHERE id=951020", String.class));
        assertEquals(0L, db.queryForObject("SELECT COUNT(*) FROM fams_scrap_disposition", Long.class));
        String claim = "{\"assetVersion\":1,\"lockVersion\":0}";
        String claimKey = UUID.randomUUID().toString();
        var claimed = write(fixture.warehouse, id, "claim", 1, claimKey, claim);
        assertEquals(200, claimed.statusCode(), claimed.body());
        assertEquals(claimed.body(), write(fixture.warehouse, id, "claim", 1, claimKey, claim).body());
        assertEquals(409, write(fixture.otherWarehouse, id, "claim", 1,
                UUID.randomUUID().toString(), claim).statusCode());
        assertEquals(1L, db.queryForObject("SELECT ownership_version FROM fams_scrap_request"
                + " WHERE id=?", Long.class, Long.parseLong(id)));
        assertTrue(scrapWorkbenchItem(fixture.otherWarehouse, "execution", "UNCLAIMED", id).isEmpty());
        assertTrue(scrapWorkbenchItem(fixture.otherWarehouse, "execution", "MINE", id).isEmpty());
        var owner = scrapWorkbenchItem(fixture.warehouse, "execution", "MINE", id).orElseThrow();
        assertEquals("CONTINUE", owner.path("action").asText());
        assertEquals("951003", owner.path("processorAccountId").asText());
        var observer = scrapWorkbenchItem(fixture.otherWarehouse, "execution", "ALL", id).orElseThrow();
        assertEquals("VIEW", observer.path("action").asText());
        assertEquals(owner.path("processorAccountId"), observer.path("processorAccountId"));

        var execution = json.createObjectNode().put("assetVersion", 1).put("lockVersion", 0)
                .put("ownershipVersion", 1).put("observedCode", "REP-ASSET-951020")
                .put("locationId", "951001").put("locationVersion", 0)
                .put("custodianEmployeeId", "951003").put("custodianVersion", 0)
                .put("occurredAt", java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString())
                .put("physicalIdentityVerified", true).put("evidence", "原处理库管已现场核对实物身份及待处置保管依据")
                .put("dispositionMethod", "待处置保管");
        String executeKey = UUID.randomUUID().toString();
        String input = json.writeValueAsString(execution);
        assertEquals(403, write(fixture.otherWarehouse, id, "execute", 2, executeKey, input).statusCode());
        assertEquals(409, write(fixture.warehouse, id, "execute", 2, executeKey,
                input.replace("REP-ASSET-951020", "WRONG-ORIGINAL")).statusCode());
        db.execute("CREATE TRIGGER owned_scrap_audit_failure BEFORE INSERT ON fams_audit_event"
                + " FOR EACH ROW BEGIN IF NEW.action='SCRAP_EXECUTED' THEN SIGNAL"
                + " SQLSTATE '45000' SET MESSAGE_TEXT='owned scrap execution audit failure'; END IF; END");
        try {
            assertEquals(500, write(fixture.warehouse, id, "execute", 2, executeKey, input).statusCode());
            assertEquals("PENDING_SCRAP", db.queryForObject(
                    "SELECT lifecycle_status FROM fams_asset WHERE id=951020", String.class));
            assertEquals(0L, db.queryForObject("SELECT COUNT(*) FROM fams_scrap_disposition", Long.class));
        } finally {
            db.execute("DROP TRIGGER owned_scrap_audit_failure");
        }
        var executed = write(fixture.warehouse, id, "execute", 2, executeKey, input);
        assertEquals(200, executed.statusCode(), executed.body());
        assertEquals(executed.body(), write(fixture.warehouse, id, "execute", 2, executeKey, input).body());
        assertEquals("SCRAPPED", db.queryForObject(
                "SELECT lifecycle_status FROM fams_asset WHERE id=951020", String.class));
        assertEquals("PENDING_DISPOSITION", db.queryForObject(
                "SELECT disposition_status FROM fams_scrap_disposition WHERE request_id=?", String.class, Long.parseLong(id)));
        assertEquals(0L, db.queryForObject("SELECT COUNT(*) FROM fams_asset_business_lock"
                + " WHERE asset_id=951020 AND released_at IS NULL", Long.class));
        assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM fams_todo WHERE business_type='SCRAP'"
                + " AND business_id=? AND todo_type='DISPOSITION' AND todo_status='OPEN'", Long.class, Long.parseLong(id)));
        assertEquals("EXECUTED", scrapWorkbenchItem(secondAdmin, "approvals", "HISTORY", id)
                .orElseThrow().path("status").asText());
        var disposition = scrapWorkbenchItem(fixture.warehouse, "execution", "MINE", id).orElseThrow();
        assertEquals("DISPOSITION", disposition.path("stage").asText());
        assertEquals("VIEW", scrapWorkbenchItem(fixture.otherWarehouse, "execution", "ALL", id)
                .orElseThrow().path("action").asText());
    }

    private Session secondAssetAdmin() throws Exception {
        var json = new tools.jackson.databind.ObjectMapper();
        String body = json.writeValueAsString(java.util.Map.of("username", "rep10", "password",
                RepairHttpRuntimeCase.PASSWORD));
        var response = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/auth/login"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return new Session(response.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0],
                json.readTree(response.body()).path("csrfToken").asText());
    }

    private HttpResponse<String> scrapWorkbench(Session session, String pool, String queue) throws Exception {
        var uri = URI.create("http://127.0.0.1:" + port + "/api/v1/workbench/" + pool + "?businessType=SCRAP&queue="
                + queue);
        return http.send(HttpRequest.newBuilder(uri).header("Cookie", session.cookie()).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private java.util.Optional<tools.jackson.databind.JsonNode> scrapWorkbenchItem(
            Session session, String pool, String queue, String id) throws Exception {
        var response = scrapWorkbench(session, pool, queue);
        assertEquals(200, response.statusCode(), response.body());
        return new tools.jackson.databind.ObjectMapper().readTree(response.body()).path("items").valueStream()
                .filter(row -> id.equals(row.path("businessId").asText())).findFirst();
    }

    @Test
    void rejectionRestoresValidCustodyAndKeepsInvalidCustodyFrozen() throws Exception {
        var json = new tools.jackson.databind.ObjectMapper();
        var first = json.readTree(submit(fixture.employee, UUID.randomUUID().toString(), INPUT).body());
        String body = "{\"assetVersion\":1,\"lockVersion\":0,\"result\":\"REJECT\","
                + "\"reason\":\"经核对无需报废\"}";
        var rejected = write(fixture.admin, first.path("id").asText(), "decision", 0,
                UUID.randomUUID().toString(), body);
        assertEquals(200, rejected.statusCode(), rejected.body());
        assertEquals("REJECTED", json.readTree(rejected.body()).path("status").asText());
        assertEquals("IN_USE", db.queryForObject(
                "SELECT lifecycle_status FROM fams_asset WHERE id=951020", String.class));
        assertEquals(0L, db.queryForObject("SELECT COUNT(*) FROM fams_asset_business_lock"
                + " WHERE asset_id=951020 AND released_at IS NULL", Long.class));
        var next = json.readTree(submit(fixture.employee, UUID.randomUUID().toString(),
                INPUT.replace("\"assetVersion\":0", "\"assetVersion\":2")).body());
        db.update("UPDATE fams_employee SET status='DISABLED' WHERE id=951002");
        var frozen = write(fixture.admin, next.path("id").asText(), "decision", 0,
                UUID.randomUUID().toString(), body.replace("\"assetVersion\":1", "\"assetVersion\":3"));
        assertEquals(200, frozen.statusCode(), frozen.body());
        assertEquals("RESTORE_REQUIRED", json.readTree(frozen.body()).path("status").asText());
        assertEquals("PENDING_SCRAP", db.queryForObject(
                "SELECT lifecycle_status FROM fams_asset WHERE id=951020", String.class));
        assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM fams_asset_business_lock"
                + " WHERE asset_id=951020 AND released_at IS NULL", Long.class));
    }

    @Test
    void cancellationRestoresValidCustodyAndRetainsInvalidCustodyForCorrection() throws Exception {
        var json = new tools.jackson.databind.ObjectMapper();
        var submitted = submit(fixture.employee, UUID.randomUUID().toString(), INPUT);
        assertEquals(200, submitted.statusCode(), submitted.body());
        String id = json.readTree(submitted.body()).path("id").asText();
        String body = "{\"assetVersion\":1,\"lockVersion\":0,\"reason\":\"撤回报废申请\"}";
        assertEquals(403, write(fixture.other, id, "cancel", 0, UUID.randomUUID().toString(), body).statusCode());
        assertEquals(409, write(fixture.employee, id, "cancel", 1, UUID.randomUUID().toString(), body).statusCode());
        String key = UUID.randomUUID().toString();
        var cancelled = write(fixture.employee, id, "cancel", 0, key, body);
        assertEquals(200, cancelled.statusCode(), cancelled.body());
        assertEquals("CANCELLED", json.readTree(cancelled.body()).path("status").asText());
        assertEquals(cancelled.body(), write(fixture.employee, id, "cancel", 0, key, body).body());
        assertEquals("IN_USE", db.queryForObject("SELECT lifecycle_status FROM fams_asset WHERE id=951020", String.class));
        assertEquals(0L, db.queryForObject("SELECT COUNT(*) FROM fams_asset_business_lock"
                + " WHERE asset_id=951020 AND released_at IS NULL", Long.class));
        submitted = submit(fixture.employee, UUID.randomUUID().toString(), INPUT.replace("\"assetVersion\":0", "\"assetVersion\":2"));
        assertEquals(200, submitted.statusCode(), submitted.body());
        id = json.readTree(submitted.body()).path("id").asText();
        var approval = write(fixture.admin, id, "decision", 0, UUID.randomUUID().toString(),
                "{\"assetVersion\":3,\"lockVersion\":0,\"result\":\"APPROVE\",\"reason\":\"核对完毕\",\"approvedDisposition\":\"销毁\"}");
        assertEquals(200, approval.statusCode(), approval.body());
        body = body.replace("\"assetVersion\":1", "\"assetVersion\":3");
        assertEquals(409, write(fixture.employee, id, "cancel", 1, UUID.randomUUID().toString(), body).statusCode());
        db.update("UPDATE fams_employee SET status='DISABLED' WHERE id=951002");
        var frozen = write(fixture.admin, id, "cancel", 1, UUID.randomUUID().toString(), body);
        assertEquals(200, frozen.statusCode(), frozen.body());
        assertEquals("RESTORE_REQUIRED", json.readTree(frozen.body()).path("status").asText());
        assertEquals("PENDING_SCRAP", db.queryForObject("SELECT lifecycle_status FROM fams_asset WHERE id=951020", String.class));
        assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM fams_asset_business_lock"
                + " WHERE asset_id=951020 AND released_at IS NULL", Long.class));
        assertEquals(List.of("RESTORE_REQUIRED"), db.queryForList("SELECT todo_type FROM fams_todo"
                + " WHERE business_type='SCRAP' AND business_id=? AND todo_status='OPEN'", String.class, id));
    }

    @Test
    void correctionReopensInvalidTargetsAndRestoresFrozenScrapIntoApprovedBin() throws Exception {
        var json = new tools.jackson.databind.ObjectMapper();
        var submitted = json.readTree(submit(fixture.employee, UUID.randomUUID().toString(), INPUT).body());
        String id = submitted.path("id").asText();
        db.update("UPDATE fams_employee SET status='DISABLED' WHERE id=951002");
        var frozen = write(fixture.admin, id, "decision", 0, UUID.randomUUID().toString(),
                "{\"assetVersion\":1,\"lockVersion\":0,\"result\":\"REJECT\",\"reason\":\"经核对无需报废\"}");
        assertEquals(200, frozen.statusCode(), frozen.body());
        assertEquals("RESTORE_REQUIRED", json.readTree(frozen.body()).path("status").asText());
        assertEquals(404, get(fixture.warehouse, "/" + id).statusCode());
        var scrapPool = getWorkbench(fixture.warehouse, "/execution?queue=ALL&businessType=SCRAP");
        assertEquals(200, scrapPool.statusCode());
        assertTrue(json.readTree(scrapPool.body()).path("items").valueStream()
                .noneMatch(item -> id.equals(item.path("businessId").asText())));
        String open = "{\"assetVersion\":1,\"lockVersion\":0,\"locationId\":\"951000\",\"locationVersion\":0,"
                + "\"reason\":\"原保管人已停用，指定有效仓位重新入库\"}";
        assertEquals(403, write(fixture.other, id, "corrections", 1, UUID.randomUUID().toString(), open).statusCode());
        assertEquals(409, write(fixture.admin, id, "corrections", 0, UUID.randomUUID().toString(), open).statusCode());
        db.update("UPDATE fams_location SET status='DISABLED' WHERE id=951000");
        assertEquals(409, write(fixture.admin, id, "corrections", 1, UUID.randomUUID().toString(), open).statusCode());
        db.update("UPDATE fams_location SET status='ACTIVE' WHERE id=951000");
        String requestKey = UUID.randomUUID().toString();
        var opened = write(fixture.admin, id, "corrections", 1, requestKey, open);
        assertEquals(200, opened.statusCode(), opened.body());
        assertEquals(opened.body(), write(fixture.admin, id, "corrections", 1, requestKey, open).body());
        assertEquals(409, write(fixture.admin, id, "corrections", 1, UUID.randomUUID().toString(), open).statusCode());
        assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM fams_scrap_correction WHERE request_id=?"
                + " AND active_guard=1", Long.class, Long.parseLong(id)));
        String cid = json.readTree(get(fixture.admin, "/" + id).body()).path("correction").path("id").asText();
        assertEquals(404, getWorkbench(fixture.otherWarehouse, "/execution/scrap-corrections/" + cid).statusCode());
        assertEquals(List.of("CORRECTION_DECIDE"), db.queryForList("SELECT todo_type FROM fams_todo"
                + " WHERE business_type='SCRAP' AND business_id=? AND todo_status='OPEN'", String.class, id));
        String decide = "{\"assetVersion\":1,\"lockVersion\":0,\"result\":\"APPROVE\","
                + "\"reason\":\"批准按有效仓位受控纠正恢复在库\"}";
        db.update("UPDATE fams_warehouse SET status='DISABLED' WHERE id=951000");
        assertEquals(409, write(fixture.admin, "corrections/" + cid, "decision", 0,
                UUID.randomUUID().toString(), decide).statusCode());
        db.update("UPDATE fams_warehouse SET status='ACTIVE' WHERE id=951000");
        var bounced = write(fixture.admin, "corrections/" + cid, "decision", 0, UUID.randomUUID().toString(),
                decide.replace("\"APPROVE\"", "\"REJECT\"").replace("批准按有效仓位受控纠正恢复在库", "仓位需重新核实"));
        assertEquals(200, bounced.statusCode(), bounced.body());
        assertEquals("REJECTED", json.readTree(bounced.body()).path("status").asText());
        assertEquals(404, getWorkbench(fixture.otherWarehouse, "/execution/scrap-corrections/" + cid).statusCode());
        assertEquals(List.of("RESTORE_REQUIRED"), db.queryForList("SELECT todo_type FROM fams_todo"
                + " WHERE business_type='SCRAP' AND business_id=? AND todo_status='OPEN'", String.class, id));
        var retried = write(fixture.admin, id, "corrections", 1, UUID.randomUUID().toString(), open);
        assertEquals(200, retried.statusCode(), retried.body());
        cid = json.readTree(get(fixture.admin, "/" + id).body()).path("correction").path("id").asText();
        String approveKey = UUID.randomUUID().toString();
        var approved = write(fixture.admin, "corrections/" + cid, "decision", 0, approveKey, decide);
        assertEquals(200, approved.statusCode(), approved.body());
        assertEquals(approved.body(), write(fixture.admin, "corrections/" + cid, "decision", 0, approveKey, decide).body());
        var shared = get(fixture.warehouse, "/" + id);
        assertEquals(200, shared.statusCode(), shared.body());
        assertEquals(true, json.readTree(shared.body()).path("actions").path("claimCorrection").asBoolean());
        assertEquals(200, get(fixture.otherWarehouse, "/" + id).statusCode());
        String readonly = "/execution/scrap-corrections/" + cid;
        var awaitingClaim = getWorkbench(fixture.otherWarehouse, readonly);
        assertEquals(200, awaitingClaim.statusCode(), awaitingClaim.body());
        assertTrue(json.readTree(awaitingClaim.body()).path("processorName").isNull());
        assertEquals("WAITING_WAREHOUSE_CLAIM", json.readTree(awaitingClaim.body()).path("status").asText());
        assertEquals(403, getWorkbench(fixture.other, readonly).statusCode());
        assertEquals(403, getWorkbench(fixture.admin, readonly).statusCode());
        assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM fams_todo WHERE business_type='SCRAP'"
                + " AND business_id=? AND todo_type='CORRECTION_CLAIM' AND todo_status='OPEN'", Long.class, id));
        String claim = "{\"assetVersion\":1,\"lockVersion\":0}";
        String claimKey = UUID.randomUUID().toString();
        assertEquals(403, write(fixture.other, "corrections/" + cid, "claim", 1,
                UUID.randomUUID().toString(), claim).statusCode());
        var claimed = write(fixture.warehouse, "corrections/" + cid, "claim", 1, claimKey, claim);
        assertEquals(200, claimed.statusCode(), claimed.body());
        assertEquals(claimed.body(), write(fixture.warehouse, "corrections/" + cid, "claim", 1, claimKey, claim).body());
        assertEquals(404, get(fixture.otherWarehouse, "/" + id).statusCode());
        var summary = getWorkbench(fixture.otherWarehouse, readonly);
        assertEquals(200, summary.statusCode(), summary.body());
        assertEquals("no-store", summary.headers().firstValue("Cache-Control").orElseThrow());
        var data = json.readTree(summary.body());
        assertEquals(9, data.size());
        assertEquals(id, data.path("scrapRequestId").asText());
        assertEquals(cid, data.path("correctionId").asText());
        assertEquals("REP-ASSET-951020", data.path("assetCode").asText());
        assertEquals("PROCESSING", data.path("status").asText());
        assertTrue(data.path("processorName").isString());
        assertTrue(data.path("assetName").isString());
        assertTrue(data.path("targetCode").isString());
        assertTrue(data.path("targetName").isString());
        assertTrue(data.path("changedAt").isString());
        assertEquals(409, write(fixture.otherWarehouse, "corrections/" + cid, "claim", 1,
                UUID.randomUUID().toString(), claim).statusCode());
        var execution = json.createObjectNode().put("assetVersion", 1).put("lockVersion", 0)
                .put("ownershipVersion", 1).put("locationVersion", 0).put("observedCode", "REP-ASSET-951020")
                .put("occurredAt", java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString())
                .put("physicalIdentityVerified", true).put("evidence", "库管现场核对原机后按批准仓位重新入库保管");
        String executeKey = UUID.randomUUID().toString();
        String body = json.writeValueAsString(execution);
        assertEquals(403, write(fixture.otherWarehouse, "corrections/" + cid, "execute", 2,
                UUID.randomUUID().toString(), body).statusCode());
        assertEquals(409, write(fixture.warehouse, "corrections/" + cid, "execute", 2,
                UUID.randomUUID().toString(), body.replace("REP-ASSET-951020", "WRONG-ORIGINAL")).statusCode());
        var evidenceShort = write(fixture.warehouse, "corrections/" + cid, "execute", 2,
                UUID.randomUUID().toString(), body.replace("库管现场核对原机后按批准仓位重新入库保管", "依据不足"));
        assertEquals(400, evidenceShort.statusCode(), evidenceShort.body());
        db.execute("CREATE TRIGGER owned_scrap_audit_failure BEFORE INSERT ON fams_audit_event"
                + " FOR EACH ROW BEGIN IF NEW.action='SCRAP_CORRECTION_EXECUTED' THEN SIGNAL"
                + " SQLSTATE '45000' SET MESSAGE_TEXT='owned scrap correction audit failure'; END IF; END");
        try {
            assertEquals(500, write(fixture.warehouse, "corrections/" + cid, "execute", 2, executeKey, body).statusCode());
            assertEquals("PENDING_SCRAP", db.queryForObject(
                    "SELECT lifecycle_status FROM fams_asset WHERE id=951020", String.class));
            assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM fams_asset_business_lock"
                    + " WHERE asset_id=951020 AND released_at IS NULL", Long.class));
            assertEquals("PROCESSING", db.queryForObject("SELECT correction_status FROM fams_scrap_correction"
                    + " WHERE id=?", String.class, Long.parseLong(cid)));
        } finally {
            db.execute("DROP TRIGGER owned_scrap_audit_failure");
        }
        var executed = write(fixture.warehouse, "corrections/" + cid, "execute", 2, executeKey, body);
        assertEquals(200, executed.statusCode(), executed.body());
        assertEquals(executed.body(), write(fixture.warehouse, "corrections/" + cid, "execute", 2, executeKey, body).body());
        assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM fams_scrap_receipt WHERE operation=?",
                Long.class, "CORRECTION_EXECUTE:" + cid));
        var restored = db.queryForMap("SELECT lifecycle_status,custody_type,storage_warehouse_id,"
                + "current_location_id,using_organization_id,responsible_employee_id FROM fams_asset WHERE id=951020");
        assertEquals("IN_STOCK", restored.get("lifecycle_status"));
        assertEquals("STORAGE", restored.get("custody_type"));
        assertEquals(951000L, restored.get("storage_warehouse_id"));
        assertEquals(951000L, restored.get("current_location_id"));
        assertEquals(null, restored.get("using_organization_id"));
        assertEquals(null, restored.get("responsible_employee_id"));
        assertEquals("CORRECTED", db.queryForObject("SELECT request_status FROM fams_scrap_request WHERE id=?",
                String.class, Long.parseLong(id)));
        assertEquals("COMPLETED", db.queryForObject("SELECT correction_status FROM fams_scrap_correction WHERE id=?",
                String.class, Long.parseLong(cid)));
        var corrected = json.readTree(get(fixture.warehouse, "/" + id).body());
        assertEquals(cid, corrected.path("correction").path("id").asText());
        assertEquals("COMPLETED", corrected.path("correction").path("status").asText());
        var archived = getWorkbench(fixture.otherWarehouse, readonly);
        assertEquals(200, archived.statusCode(), archived.body());
        assertEquals("COMPLETED", json.readTree(archived.body()).path("status").asText());
        assertEquals(false, corrected.path("actions").path("executeCorrection").asBoolean());
        assertEquals(0L, db.queryForObject("SELECT COUNT(*) FROM fams_asset_business_lock"
                + " WHERE asset_id=951020 AND released_at IS NULL", Long.class));
        assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM fams_asset_business_lock"
                + " WHERE asset_id=951020 AND release_reason='SCRAP_CORRECTED'", Long.class));
        assertEquals(0L, db.queryForObject("SELECT COUNT(*) FROM fams_todo WHERE business_type='SCRAP'"
                + " AND business_id=? AND todo_status='OPEN'", Long.class, id));
        assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM fams_asset_timeline_event WHERE asset_id=951020"
                + " AND event_type='SCRAP_CORRECTED_RESTORED'", Long.class));
    }

    private HttpResponse<String> getWorkbench(Session session, String path) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/workbench" + path))
                .header("Cookie", session.cookie()).GET().build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void reversalRestoresUnDisposedScrapIntoApprovedBinAndKeepsOriginalScrapFacts() throws Exception {
        var json = new tools.jackson.databind.ObjectMapper();
        String asset = "951023";
        var submitted = json.readTree(submit(fixture.warehouse, UUID.randomUUID().toString(),
                INPUT.replace("951020", asset)).body());
        String id = submitted.path("id").asText();
        assertEquals(200, write(fixture.admin, id, "decision", 0, UUID.randomUUID().toString(), approval()).statusCode());
        assertEquals(200, write(fixture.warehouse, id, "claim", 1, UUID.randomUUID().toString(),
                "{\"assetVersion\":1,\"lockVersion\":0}").statusCode());
        var execution = json.createObjectNode().put("assetVersion", 1).put("lockVersion", 0)
                .put("ownershipVersion", 1).put("observedCode", "REP-ASSET-" + asset)
                .put("locationId", "951001").put("locationVersion", 0)
                .put("custodianEmployeeId", "951003").put("custodianVersion", 0)
                .put("occurredAt", java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString())
                .put("physicalIdentityVerified", true).put("evidence", "核验原机并实际接收保管后执行报废等待处置")
                .put("dispositionMethod", "待处置保管");
        var executed = write(fixture.warehouse, id, "execute", 2, UUID.randomUUID().toString(),
                json.writeValueAsString(execution));
        assertEquals(200, executed.statusCode(), executed.body());
        assertEquals("SCRAPPED", db.queryForObject(
                "SELECT lifecycle_status FROM fams_asset WHERE id=" + asset, String.class));
        var originalRequest = db.queryForMap("SELECT * FROM fams_scrap_request WHERE id=?", Long.parseLong(id));
        var pendingDisposal = db.queryForMap("SELECT * FROM fams_scrap_disposition WHERE request_id=?",
                Long.parseLong(id));
        var pending = json.createObjectNode().put("assetVersion", 2)
                .put("foundAt", java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString())
                .put("temporaryLocationId", "951001").put("temporaryLocationVersion", 0)
                .put("temporaryCustodianEmployeeId", "951003").put("locationId", "951000").put("locationVersion", 0)
                .put("reason", "尚未办理遗失核销的报废单据申请找回");
        var unregistered = write(fixture.admin, id, "recoveries", 3, UUID.randomUUID().toString(),
                json.writeValueAsString(pending));
        assertEquals(409, unregistered.statusCode(), unregistered.body());
        org.junit.jupiter.api.Assertions.assertTrue(unregistered.body().contains("SCRAP_RECOVERY_NOT_ALLOWED"),
                unregistered.body());
        String open = "{\"assetVersion\":2,\"locationId\":\"951000\",\"locationVersion\":0,"
                + "\"reason\":\"原机被误判报废且尚未实际处置，申请重新验收入库\"}";
        assertEquals(403, write(fixture.employee, id, "reversals", 3, UUID.randomUUID().toString(), open).statusCode());
        assertEquals(403, write(fixture.system, id, "reversals", 3, UUID.randomUUID().toString(), open).statusCode());
        assertEquals(409, write(fixture.otherWarehouse, id, "reversals", 2, UUID.randomUUID().toString(), open).statusCode());
        assertEquals(409, write(fixture.otherWarehouse, id, "reversals", 3, UUID.randomUUID().toString(),
                open.replace("\"assetVersion\":2", "\"assetVersion\":1")).statusCode());
        db.update("UPDATE fams_location SET status='DISABLED' WHERE id=951000");
        var targetGone = write(fixture.otherWarehouse, id, "reversals", 3, UUID.randomUUID().toString(), open);
        assertEquals(409, targetGone.statusCode(), targetGone.body());
        org.junit.jupiter.api.Assertions.assertTrue(targetGone.body().contains("SCRAP_REVERSAL_TARGET_CHANGED"),
                targetGone.body());
        db.update("UPDATE fams_location SET status='ACTIVE' WHERE id=951000");
        String requestKey = UUID.randomUUID().toString();
        var opened = write(fixture.otherWarehouse, id, "reversals", 3, requestKey, open);
        assertEquals(200, opened.statusCode(), opened.body());
        assertEquals(opened.body(), write(fixture.otherWarehouse, id, "reversals", 3, requestKey, open).body());
        assertEquals(409, write(fixture.otherWarehouse, id, "reversals", 3, UUID.randomUUID().toString(), open).statusCode());
        assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM fams_scrap_reversal WHERE request_id=?"
                + " AND active_guard=1", Long.class, Long.parseLong(id)));
        String rid = json.readTree(get(fixture.admin, "/" + id).body()).path("reversal").path("id").asText();
        assertEquals(List.of("REVERSAL_DECIDE"), db.queryForList("SELECT todo_type FROM fams_todo"
                + " WHERE business_type='SCRAP' AND business_id=? AND todo_status='OPEN'", String.class, id));
        var suspended = json.createObjectNode().put("requestVersion", 3).put("ownershipVersion", 1)
                .put("observedCode", "REP-ASSET-" + asset).put("method", "待处置保管").put("recipient", "现场处置对象")
                .put("operatorEmployeeId", "951003").put("operatorVersion", 0)
                .put("occurredAt", java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString());
        suspended.putArray("evidenceObjectIds").add(UUID.randomUUID().toString());
        var blocked = write(fixture.warehouse, id, "disposition/complete", 0, UUID.randomUUID().toString(),
                json.writeValueAsString(suspended));
        assertEquals(409, blocked.statusCode(), blocked.body());
        org.junit.jupiter.api.Assertions.assertTrue(blocked.body().contains("SCRAP_DISPOSITION_REVERSAL_OPEN"),
                blocked.body());
        String decide = "{\"assetVersion\":2,\"result\":\"APPROVE\",\"reason\":\"批准误报废冲正重新验收入库\"}";
        assertEquals(403, write(fixture.warehouse, "reversals/" + rid, "decision", 0,
                UUID.randomUUID().toString(), decide).statusCode());
        db.update("UPDATE fams_warehouse SET status='DISABLED' WHERE id=951000");
        assertEquals(409, write(fixture.admin, "reversals/" + rid, "decision", 0,
                UUID.randomUUID().toString(), decide).statusCode());
        db.update("UPDATE fams_warehouse SET status='ACTIVE' WHERE id=951000");
        var bounced = write(fixture.admin, "reversals/" + rid, "decision", 0, UUID.randomUUID().toString(),
                decide.replace("\"APPROVE\"", "\"REJECT\"").replace("批准误报废冲正重新验收入库", "仓位需重新核实"));
        assertEquals(200, bounced.statusCode(), bounced.body());
        assertEquals("REJECTED", json.readTree(bounced.body()).path("status").asText());
        assertEquals(List.of("DISPOSITION"), db.queryForList("SELECT todo_type FROM fams_todo"
                + " WHERE business_type='SCRAP' AND business_id=? AND todo_status='OPEN'", String.class, id));
        assertEquals(951003L, db.queryForObject("SELECT assignee_account_id FROM fams_todo WHERE business_type='SCRAP'"
                + " AND business_id=? AND todo_type='DISPOSITION' AND todo_status='OPEN'", Long.class, id));
        assertEquals(409, write(fixture.admin, "reversals/" + rid, "decision", 0,
                UUID.randomUUID().toString(), decide).statusCode());
        assertEquals(200, write(fixture.otherWarehouse, id, "reversals", 3, UUID.randomUUID().toString(), open).statusCode());
        rid = json.readTree(get(fixture.admin, "/" + id).body()).path("reversal").path("id").asText();
        String approveKey = UUID.randomUUID().toString();
        var approved = write(fixture.admin, "reversals/" + rid, "decision", 0, approveKey, decide);
        assertEquals(200, approved.statusCode(), approved.body());
        assertEquals(approved.body(), write(fixture.admin, "reversals/" + rid, "decision", 0, approveKey, decide).body());
        assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM fams_todo WHERE business_type='SCRAP'"
                + " AND business_id=? AND todo_type='REVERSAL_CLAIM' AND todo_status='OPEN'", Long.class, id));
        String claim = "{\"assetVersion\":2}";
        String claimKey = UUID.randomUUID().toString();
        assertEquals(403, write(fixture.employee, "reversals/" + rid, "claim", 1,
                UUID.randomUUID().toString(), claim).statusCode());
        var claimed = write(fixture.warehouse, "reversals/" + rid, "claim", 1, claimKey, claim);
        assertEquals(200, claimed.statusCode(), claimed.body());
        assertEquals(claimed.body(), write(fixture.warehouse, "reversals/" + rid, "claim", 1, claimKey, claim).body());
        assertEquals(409, write(fixture.otherWarehouse, "reversals/" + rid, "claim", 1,
                UUID.randomUUID().toString(), claim).statusCode());
        var performance = json.createObjectNode().put("assetVersion", 2).put("ownershipVersion", 1)
                .put("locationVersion", 0).put("observedCode", "REP-ASSET-" + asset)
                .put("occurredAt", java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString())
                .put("physicalIdentityVerified", true).put("evidence", "现场核对原机身份与批准仓位一致后重新验收入库");
        String body = json.writeValueAsString(performance);
        String executeKey = UUID.randomUUID().toString();
        assertEquals(403, write(fixture.otherWarehouse, "reversals/" + rid, "execute", 2,
                UUID.randomUUID().toString(), body).statusCode());
        assertEquals(409, write(fixture.warehouse, "reversals/" + rid, "execute", 2,
                UUID.randomUUID().toString(), body.replace("REP-ASSET-" + asset, "WRONG-ORIGINAL")).statusCode());
        var thin = write(fixture.warehouse, "reversals/" + rid, "execute", 2, UUID.randomUUID().toString(),
                body.replace("现场核对原机身份与批准仓位一致后重新验收入库", "依据不足"));
        assertEquals(400, thin.statusCode(), thin.body());
        db.execute("CREATE TRIGGER owned_scrap_audit_failure BEFORE INSERT ON fams_audit_event"
                + " FOR EACH ROW BEGIN IF NEW.action='SCRAP_REVERSAL_EXECUTED' THEN SIGNAL"
                + " SQLSTATE '45000' SET MESSAGE_TEXT='owned scrap reversal audit failure'; END IF; END");
        try {
            assertEquals(500, write(fixture.warehouse, "reversals/" + rid, "execute", 2, executeKey, body).statusCode());
            assertEquals("SCRAPPED", db.queryForObject(
                    "SELECT lifecycle_status FROM fams_asset WHERE id=" + asset, String.class));
            assertEquals("PENDING_DISPOSITION", db.queryForObject("SELECT disposition_status"
                    + " FROM fams_scrap_disposition WHERE request_id=?", String.class, Long.parseLong(id)));
            assertEquals("PROCESSING", db.queryForObject("SELECT reversal_status FROM fams_scrap_reversal WHERE id=?",
                    String.class, Long.parseLong(rid)));
            assertEquals(originalRequest, db.queryForMap("SELECT * FROM fams_scrap_request WHERE id=?",
                    Long.parseLong(id)));
        } finally {
            db.execute("DROP TRIGGER owned_scrap_audit_failure");
        }
        var restored = write(fixture.warehouse, "reversals/" + rid, "execute", 2, executeKey, body);
        assertEquals(200, restored.statusCode(), restored.body());
        assertEquals(restored.body(), write(fixture.warehouse, "reversals/" + rid, "execute", 2, executeKey, body).body());
        assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM fams_scrap_receipt WHERE operation=?",
                Long.class, "REVERSAL_EXECUTE:" + rid));
        var custody = db.queryForMap("SELECT lifecycle_status,custody_type,storage_warehouse_id,"
                + "current_location_id,using_organization_id,responsible_employee_id"
                + " FROM fams_asset WHERE id=" + asset);
        assertEquals("IN_STOCK", custody.get("lifecycle_status"));
        assertEquals("STORAGE", custody.get("custody_type"));
        assertEquals(951000L, custody.get("storage_warehouse_id"));
        assertEquals(951000L, custody.get("current_location_id"));
        assertEquals(null, custody.get("using_organization_id"));
        assertEquals(null, custody.get("responsible_employee_id"));
        assertEquals(originalRequest, db.queryForMap("SELECT * FROM fams_scrap_request WHERE id=?",
                Long.parseLong(id)));
        assertEquals("COMPLETED", db.queryForObject("SELECT reversal_status FROM fams_scrap_reversal WHERE id=?",
                String.class, Long.parseLong(rid)));
        var reversed = json.readTree(get(fixture.warehouse, "/" + id).body());
        assertEquals(rid, reversed.path("reversal").path("id").asText());
        assertEquals("COMPLETED", reversed.path("reversal").path("status").asText());
        assertEquals(false, reversed.path("actions").path("executeReversal").asBoolean());
        var disposal = db.queryForMap("SELECT * FROM fams_scrap_disposition WHERE request_id=?", Long.parseLong(id));
        assertEquals("REVERSED", disposal.get("disposition_status"));
        assertEquals(1L, ((Number) disposal.get("version")).longValue());
        assertEquals(pendingDisposal.get("custody_snapshot_json"), disposal.get("custody_snapshot_json"));
        assertEquals(pendingDisposal.get("processor_account_id"), disposal.get("processor_account_id"));
        assertEquals(0L, db.queryForObject("SELECT COUNT(*) FROM fams_todo WHERE business_type='SCRAP'"
                + " AND business_id=? AND todo_status='OPEN'", Long.class, id));
        assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM fams_asset_timeline_event WHERE asset_id=" + asset
                + " AND event_type='SCRAP_REVERSED_RESTORED'", Long.class));
        var afterClosure = write(fixture.warehouse, id, "disposition/complete", 1,
                UUID.randomUUID().toString(), json.writeValueAsString(suspended));
        assertEquals(409, afterClosure.statusCode(), afterClosure.body());
        assertEquals(0L, db.queryForObject("SELECT COUNT(*) FROM fams_scrap_receipt"
                + " WHERE operation LIKE 'COMPLETE_DISPOSITION:%'", Long.class));
        var second = json.readTree(submit(fixture.warehouse, UUID.randomUUID().toString(),
                INPUT.replace("951020", "951022")).body());
        String disposed = second.path("id").asText();
        assertEquals(200, write(fixture.admin, disposed, "decision", 0, UUID.randomUUID().toString(),
                approval()).statusCode());
        assertEquals(200, write(fixture.warehouse, disposed, "claim", 1, UUID.randomUUID().toString(),
                "{\"assetVersion\":1,\"lockVersion\":0}").statusCode());
        var closing = json.createObjectNode().put("assetVersion", 1).put("lockVersion", 0)
                .put("ownershipVersion", 1).put("observedCode", "REP-ASSET-951022")
                .put("locationId", "951001").put("locationVersion", 0)
                .put("custodianEmployeeId", "951003").put("custodianVersion", 0)
                .put("occurredAt", java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString())
                .put("physicalIdentityVerified", true).put("evidence", "核验原机并实际接收保管后执行报废等待处置")
                .put("dispositionMethod", "待处置保管");
        assertEquals(200, write(fixture.warehouse, disposed, "execute", 2, UUID.randomUUID().toString(),
                json.writeValueAsString(closing)).statusCode());
        String uploadKey = UUID.randomUUID().toString();
        var proof = upload(fixture.warehouse, disposed, "disposition", 0, uploadKey);
        assertEquals(200, proof.statusCode(), proof.body());
        grantField(951003, "WAREHOUSE_OPERATOR");
        var closure = json.createObjectNode().put("requestVersion", 3).put("ownershipVersion", 1)
                .put("observedCode", "REP-ASSET-951022").put("method", "待处置保管").put("recipient", "现场处置对象")
                .put("operatorEmployeeId", "951003").put("operatorVersion", 0)
                .put("occurredAt", java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString());
        closure.putArray("evidenceObjectIds").add(json.readTree(proof.body()).path("objectId").asText());
        var closed = write(fixture.warehouse, disposed, "disposition/complete", 1,
                UUID.randomUUID().toString(), json.writeValueAsString(closure));
        assertEquals(200, closed.statusCode(), closed.body());
        var refused = write(fixture.admin, disposed, "reversals", 3, UUID.randomUUID().toString(),
                "{\"assetVersion\":2,\"locationId\":\"951000\",\"locationVersion\":0,"
                        + "\"reason\":\"已实际处置的单据申请冲正\"}");
        assertEquals(409, refused.statusCode(), refused.body());
        org.junit.jupiter.api.Assertions.assertTrue(refused.body().contains("SCRAP_REVERSAL_NOT_ALLOWED"),
                refused.body());
        var disposedRecovery = write(fixture.admin, disposed, "recoveries", 3, UUID.randomUUID().toString(),
                json.writeValueAsString(pending));
        assertEquals(409, disposedRecovery.statusCode(), disposedRecovery.body());
        org.junit.jupiter.api.Assertions.assertTrue(disposedRecovery.body().contains("SCRAP_RECOVERY_NOT_ALLOWED"),
                disposedRecovery.body());
        assertEquals("SCRAPPED", db.queryForObject(
                "SELECT lifecycle_status FROM fams_asset WHERE id=951022", String.class));
    }

    @Test
    void queryScopeHidesPendingRequestsAndExecutionCatalogFromOtherActors() throws Exception {
        var json = new tools.jackson.databind.ObjectMapper();
        var submitted = json.readTree(submit(fixture.employee, UUID.randomUUID().toString(), INPUT).body());
        String id = submitted.path("id").asText();
        assertEquals(200, get(fixture.employee, "/" + id).statusCode());
        assertEquals(200, get(fixture.admin, "/" + id).statusCode());
        assertEquals(404, get(fixture.other, "/" + id).statusCode());
        assertEquals(404, get(fixture.warehouse, "/" + id).statusCode());
        assertEquals(403, get(fixture.system, "/" + id).statusCode());
        assertEquals(0, json.readTree(get(fixture.other, "?page=1&pageSize=20").body()).path("total").asInt());
        var employee = json.readTree(get(fixture.employee, "/" + id).body());
        assertEquals(id, employee.path("id").asText());
        assertEquals("REP-ASSET-951020", employee.path("source").path("assetCode").asText());
        assertEquals(0, json.readTree(get(fixture.employee, "/eligible").body()).path("items").size());
        String approve = "{\"assetVersion\":1,\"lockVersion\":0,\"result\":\"APPROVE\","
                + "\"reason\":\"核对后批准报废\",\"approvedDisposition\":\"待处置保管\"}";
        var approved = write(fixture.admin, id, "decision", 0, UUID.randomUUID().toString(), approve);
        assertEquals(200, approved.statusCode(), approved.body());
        assertEquals(200, get(fixture.warehouse, "/" + id).statusCode());
        assertEquals(403, get(fixture.warehouse, "/" + id + "/execution-catalog/employee").statusCode());
        assertEquals(200, write(fixture.warehouse, id, "claim", 1, UUID.randomUUID().toString(),
                "{\"assetVersion\":1,\"lockVersion\":0}").statusCode());
        assertEquals(200, get(fixture.warehouse, "/" + id + "/execution-catalog/employee").statusCode());
        assertEquals(403, get(fixture.otherWarehouse, "/" + id + "/execution-catalog/location").statusCode());
    }

    @Test
    void normalBorrowingAndAnotherEmployeesAssetCannotEnterStandaloneScrap() throws Exception {
        fixture.borrowing(false);
        var loan = db.queryForMap("SELECT * FROM fams_loan WHERE asset_id=951020");
        String token = fixture.departmentMiniToken(951002);
        String route = "/api/v1/mini/scrap-requests";
        var json = new tools.jackson.databind.ObjectMapper();
        for (String asset : List.of("951020", "951021")) {
            var choices = fixture.departmentMiniRead(token, route + "/eligible?assetId=" + asset);
            assertEquals(200, choices.statusCode(), choices.body());
            assertEquals(0, json.readTree(choices.body()).path("total").asInt(-1));
            var response = departmentSubmit(token, route, INPUT.replace("951020", asset));
            assertEquals(asset.equals("951020") ? 409 : 403, response.statusCode(), response.body());
        }
        assertEquals(loan, db.queryForMap("SELECT * FROM fams_loan WHERE asset_id=951020"));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM fams_scrap_request WHERE asset_id IN (951020,951021)",
                Integer.class));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM fams_asset_business_lock WHERE asset_id IN (951020,951021)",
                Integer.class));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"request-center", "loans"})
    void nativePageUsesOpaqueSessionsAndReplaysCommittedExecution(String entryPage) throws Exception {
        var json = new tools.jackson.databind.ObjectMapper();
        var grants = new java.util.LinkedHashMap<String, Object>();
        grantField(951001, "ASSET_ADMIN");
        grantField(951002, "EMPLOYEE");
        grantField(951003, "WAREHOUSE_OPERATOR");
        for (var entry : java.util.Map.of("employee", 951002L, "admin", 951001L, "warehouse", 951003L).entrySet()) {
            var identity = new MiniWechatIdentityPort.Identity("owned-scrap-native", entry.getKey());
            db.update("INSERT INTO fams_mini_binding(account_id,identity_hash,created_at) VALUES (?,?,NOW(3))",
                    entry.getValue(), miniSessions.identityHash(identity));
            var grant = miniSessions.start(identity, UUID.randomUUID());
            grants.put(entry.getKey(), java.util.Map.of("sessionToken", grant.sessionToken(),
                    "accountId", entry.getValue().toString(), "bindingId", grant.bindingId()));
        }
        var script = java.nio.file.Path.of(System.getProperty("user.dir")).getParent()
                .resolve("apps/miniprogram/test/runtime-scrap-http.mjs");
        var correctionRequest = json.readTree(submit(fixture.other, UUID.randomUUID().toString(),
                INPUT.replace("951020", "951021")).body()).path("id").asText();
        var approvedLinked = write(fixture.admin, correctionRequest, "decision", 0, UUID.randomUUID().toString(),
                "{\"assetVersion\":1,\"lockVersion\":0,\"result\":\"APPROVE\",\"reason\":\"核对完毕\","
                        + "\"approvedDisposition\":\"待处置保管\"}");
        assertEquals(200, approvedLinked.statusCode(), approvedLinked.body());
        var frozen = write(fixture.admin, correctionRequest, "cancel", 1, UUID.randomUUID().toString(),
                "{\"assetVersion\":1,\"lockVersion\":0,\"reason\":\"撤回报废申请\"}");
        assertEquals(200, frozen.statusCode(), frozen.body());
        assertEquals("RESTORE_REQUIRED", json.readTree(frozen.body()).path("status").asText());
        var reversalRequest = json.readTree(submit(fixture.warehouse, UUID.randomUUID().toString(),
                INPUT.replace("951020", "951023")).body()).path("id").asText();
        assertEquals(200, write(fixture.admin, reversalRequest, "decision", 0, UUID.randomUUID().toString(),
                "{\"assetVersion\":1,\"lockVersion\":0,\"result\":\"APPROVE\",\"reason\":\"核对完毕\","
                        + "\"approvedDisposition\":\"待处置保管\"}").statusCode());
        assertEquals(200, write(fixture.warehouse, reversalRequest, "claim", 1, UUID.randomUUID().toString(),
                "{\"assetVersion\":1,\"lockVersion\":0}").statusCode());
        var pendingDisposal = json.createObjectNode().put("assetVersion", 1).put("lockVersion", 0)
                .put("ownershipVersion", 1).put("observedCode", "REP-ASSET-951023")
                .put("locationId", "951001").put("locationVersion", 0)
                .put("custodianEmployeeId", "951003").put("custodianVersion", 0)
                .put("occurredAt", java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString())
                .put("physicalIdentityVerified", true).put("evidence", "核验原机并实际接收保管后执行报废等待处置")
                .put("dispositionMethod", "待处置保管");
        var executedPending = write(fixture.warehouse, reversalRequest, "execute", 2, UUID.randomUUID().toString(),
                json.writeValueAsString(pendingDisposal));
        assertEquals(200, executedPending.statusCode(), executedPending.body());
        var builder = new ProcessBuilder("rtk", "proxy", System.getProperty("fams.test.node",
                System.getenv().getOrDefault("FAMS_TEST_NODE_EXECUTABLE", "node")), script.toString())
                .redirectErrorStream(true);
        builder.environment().put("FAMS_TEST_API_PORT", Integer.toString(port));
        builder.environment().put("FAMS_TEST_SCRAP_ENTRY", entryPage);
        builder.environment().put("FAMS_TEST_SCRAP_GRANTS", json.writeValueAsString(grants));
        builder.environment().put("FAMS_TEST_SCRAP_CORRECTION_REQUEST", correctionRequest);
        builder.environment().put("FAMS_TEST_SCRAP_REVERSAL_REQUEST", reversalRequest);
        var process = builder.start();
        try {
            org.junit.jupiter.api.Assertions.assertTrue(process.waitFor(45, java.util.concurrent.TimeUnit.SECONDS));
            String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(0, process.exitValue(), output);
            org.junit.jupiter.api.Assertions.assertTrue(output.contains("\"nativeScrapExecuted\":true"), output);
            org.junit.jupiter.api.Assertions.assertTrue(output.contains("\"nativeScrapAttachments\":true"), output);
            org.junit.jupiter.api.Assertions.assertTrue(output.contains("\"nativeDispositionClosed\":true"), output);
            org.junit.jupiter.api.Assertions.assertTrue(output.contains("\"nativeScrapCorrectionClosed\":true"), output);
            org.junit.jupiter.api.Assertions.assertTrue(output.contains("\"nativeScrapReversalClosed\":true"), output);
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
        assertEquals("SCRAPPED", db.queryForObject("SELECT lifecycle_status FROM fams_asset WHERE id=951020", String.class));
        assertEquals("IN_STOCK", db.queryForObject("SELECT lifecycle_status FROM fams_asset WHERE id=951021", String.class));
        assertEquals("STORAGE", db.queryForObject("SELECT custody_type FROM fams_asset WHERE id=951021", String.class));
        assertEquals(951000L, db.queryForObject("SELECT storage_warehouse_id FROM fams_asset WHERE id=951021", Long.class));
        assertEquals("CORRECTED", db.queryForObject("SELECT request_status FROM fams_scrap_request WHERE id=?",
                String.class, Long.parseLong(correctionRequest)));
        assertEquals(0L, db.queryForObject("SELECT COUNT(*) FROM fams_asset_business_lock"
                + " WHERE asset_id=951021 AND released_at IS NULL", Long.class));
        assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM fams_scrap_receipt"
                + " WHERE operation LIKE 'CORRECTION_EXECUTE:%'", Long.class));
        assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM fams_scrap_disposition WHERE request_id"
                + " IN (SELECT id FROM fams_scrap_request WHERE asset_id=951020)", Long.class));
        assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM fams_scrap_receipt WHERE operation LIKE 'EXECUTE:%'"
                + " AND scrap_request_id IN (SELECT id FROM fams_scrap_request WHERE asset_id=951020)", Long.class));
        assertEquals(2L, db.queryForObject("SELECT COUNT(*) FROM fams_attachment WHERE business_type IN ('SCRAP','SCRAP_DISPOSITION')", Long.class));
        assertEquals(2L, db.queryForObject("SELECT COUNT(*) FROM fams_scrap_receipt WHERE operation LIKE 'ATTACHMENT:%'", Long.class));
        assertEquals("DISPOSED", db.queryForObject("SELECT disposition_status FROM fams_scrap_disposition"
                + " WHERE request_id IN (SELECT id FROM fams_scrap_request WHERE asset_id=951020)", String.class));
        assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM fams_scrap_receipt"
                + " WHERE operation LIKE 'COMPLETE_DISPOSITION:%'", Long.class));
        assertEquals("IN_STOCK", db.queryForObject("SELECT lifecycle_status FROM fams_asset WHERE id=951023", String.class));
        assertEquals("STORAGE", db.queryForObject("SELECT custody_type FROM fams_asset WHERE id=951023", String.class));
        assertEquals(951000L, db.queryForObject("SELECT storage_warehouse_id FROM fams_asset WHERE id=951023", Long.class));
        assertEquals(951000L, db.queryForObject("SELECT current_location_id FROM fams_asset WHERE id=951023", Long.class));
        assertEquals("EXECUTED", db.queryForObject("SELECT request_status FROM fams_scrap_request WHERE id=?",
                String.class, Long.parseLong(reversalRequest)));
        assertEquals("REVERSED", db.queryForObject("SELECT disposition_status FROM fams_scrap_disposition WHERE request_id=?",
                String.class, Long.parseLong(reversalRequest)));
        assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM fams_scrap_reversal WHERE request_id=?"
                + " AND reversal_status='COMPLETED'", Long.class, Long.parseLong(reversalRequest)));
        assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM fams_scrap_receipt"
                + " WHERE operation LIKE 'REVERSAL_EXECUTE:%'", Long.class));
        assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM fams_asset_timeline_event WHERE asset_id=951023"
                + " AND event_type='SCRAP_REVERSED_RESTORED'", Long.class));
        assertEquals(0L, db.queryForObject("SELECT COUNT(*) FROM fams_todo WHERE business_type='SCRAP'"
                + " AND business_id=? AND todo_status='OPEN'", Long.class, reversalRequest));

    }


    @Test
    void requestAttachmentsAreScannedAtomicVersionedAndRetriedAfterApproval() throws Exception {
        String id = scrapId();
        String key = UUID.randomUUID().toString();
        assertEquals(403, upload(fixture.other, id, "request", 0, key).statusCode());
        SCAN.set(com.fams.attachment.MalwareScanner.Result.INFECTED);
        assertEquals(422, upload(fixture.employee, id, "request", 0, key).statusCode());
        SCAN.set(com.fams.attachment.MalwareScanner.Result.UNAVAILABLE);
        assertEquals(503, upload(fixture.employee, id, "request", 0, key).statusCode());
        SCAN.set(com.fams.attachment.MalwareScanner.Result.CLEAN);
        db.execute("CREATE TRIGGER owned_scrap_audit_failure BEFORE INSERT ON fams_audit_event"
                + " FOR EACH ROW BEGIN IF NEW.action='SCRAP_ATTACHMENT_ADDED' THEN SIGNAL"
                + " SQLSTATE '45000' SET MESSAGE_TEXT='owned attachment audit failure'; END IF; END");
        assertEquals(500, upload(fixture.employee, id, "request", 0, key).statusCode());
        db.execute("DROP TRIGGER owned_scrap_audit_failure");
        assertEquals(0L, db.queryForObject("SELECT COUNT(*) FROM fams_attachment WHERE business_type='SCRAP'", Long.class));
        assertEquals(0L, db.queryForObject("SELECT version FROM fams_scrap_request WHERE id=?", Long.class, Long.parseLong(id)));
        var uploaded = upload(fixture.employee, id, "request", 0, key);
        assertEquals(200, uploaded.statusCode(), uploaded.body());
        try (var files = java.nio.file.Files.list(RepairHttpRuntimeCase.photoRoot)) {
            assertEquals(1L, files.count());
        }
        assertEquals(uploaded.body(), upload(fixture.employee, id, "request", 0, key).body());
        try (var files = java.nio.file.Files.list(RepairHttpRuntimeCase.photoRoot)) {
            assertEquals(1L, files.count());
        }
        String approval = approval();
        assertEquals(403, write(fixture.admin, id, "decision", 1, UUID.randomUUID().toString(), approval).statusCode());
        grantField(951001, "ASSET_ADMIN");
        var approved = write(fixture.admin, id, "decision", 1, UUID.randomUUID().toString(), approval);
        assertEquals(200, approved.statusCode(), approved.body());
        var json = new tools.jackson.databind.ObjectMapper();
        var snapshot = json.readTree(db.queryForObject("SELECT decision_snapshot_json FROM fams_scrap_request WHERE id=?",
                String.class, Long.parseLong(id)));
        assertEquals(1, snapshot.path("attachmentEvidence").size());
        String object = json.readTree(uploaded.body()).path("objectId").asText();
        var frozen = snapshot.path("attachmentEvidence").get(0);
        assertEquals(object, frozen.path("objectId").asText());
        assertEquals(db.queryForObject("SELECT content_sha256 FROM fams_attachment WHERE object_id=?", String.class, object),
                frozen.path("sha256").asText());
        org.junit.jupiter.api.Assertions.assertFalse(get(fixture.employee, "/" + id).body().contains(object));
        org.junit.jupiter.api.Assertions.assertFalse(get(fixture.admin, "").body().contains(object));
        assertEquals(uploaded.body(), upload(fixture.employee, id, "request", 0, key).body());
        assertEquals(409, upload(fixture.employee, id, "request", 2, UUID.randomUUID().toString()).statusCode());
        assertEquals(409, upload(fixture.employee, id, "request", 1, key).statusCode());
    }

    @Test
    void attachmentReadsRequireBothCurrentRecordScopeAndSensitiveGrant() throws Exception {
        String id = scrapId();
        var uploaded = upload(fixture.employee, id, "request", 0, UUID.randomUUID().toString());
        assertEquals(200, uploaded.statusCode(), uploaded.body());
        var json = new tools.jackson.databind.ObjectMapper();
        String object = json.readTree(uploaded.body()).path("objectId").asText();
        String path = "/" + id + "/attachments/request";
        assertEquals(403, get(fixture.employee, path).statusCode());
        assertEquals(403, get(fixture.admin, path).statusCode());
        grantField(951002, "EMPLOYEE");
        grantField(951007, "EMPLOYEE");
        assertEquals(404, get(fixture.other, path).statusCode());
        assertEquals(200, get(fixture.employee, path).statusCode());
        var grant = write(fixture.employee, id, "attachments/request/" + object + "/download-grant",
                1, UUID.randomUUID().toString(), "{}");
        assertEquals(200, grant.statusCode(), grant.body());
        String url = json.readTree(grant.body()).path("url").asText();
        var content = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + url))
                .header("Cookie", fixture.employee.cookie()).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, content.statusCode());
        org.junit.jupiter.api.Assertions.assertArrayEquals(png(), content.body());
        assertEquals("no-store", content.headers().firstValue("cache-control").orElseThrow());
        assertEquals(404, get(fixture.employee, url.substring("/api/v1/scrap-requests".length())
                .replace("request/", "disposition/")).statusCode());
        db.update("DELETE FROM fams_account_field_permission WHERE authorization_id=?", 951002L);
        assertEquals(403, get(fixture.employee, path).statusCode());
        assertEquals(403, get(fixture.employee, url.substring("/api/v1/scrap-requests".length())).statusCode());
    }

    @Test
    void scanRaceRejectsStaleVersionAndDispositionEvidenceKeepsTerminalRequestImmutable() throws Exception {
        String id = scrapId();
        DURING_SCAN.set(() -> db.update("UPDATE fams_scrap_request SET version=version+1 WHERE id=?", Long.parseLong(id)));
        assertEquals(409, upload(fixture.employee, id, "request", 0, UUID.randomUUID().toString()).statusCode());
        assertEquals(0L, db.queryForObject("SELECT COUNT(*) FROM fams_attachment WHERE business_type='SCRAP'", Long.class));
        var approved = write(fixture.admin, id, "decision", 1, UUID.randomUUID().toString(), approval());
        assertEquals(200, approved.statusCode(), approved.body());
        assertEquals(200, write(fixture.warehouse, id, "claim", 2, UUID.randomUUID().toString(),
                "{\"assetVersion\":1,\"lockVersion\":0}").statusCode());
        var json = new tools.jackson.databind.ObjectMapper();
        var execution = json.createObjectNode().put("assetVersion", 1).put("lockVersion", 0)
                .put("ownershipVersion", 1).put("observedCode", "REP-ASSET-951020")
                .put("locationId", "951001").put("locationVersion", 0)
                .put("custodianEmployeeId", "951003").put("custodianVersion", 0)
                .put("occurredAt", java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString())
                .put("physicalIdentityVerified", true).put("evidence", "核验原机并实际接收保管后执行报废等待处置")
                .put("dispositionMethod", "待处置保管");
        var executed = write(fixture.warehouse, id, "execute", 3, UUID.randomUUID().toString(), json.writeValueAsString(execution));
        assertEquals(200, executed.statusCode(), executed.body());
        String overdue = "/dispositions/overdue";
        var empty = get(fixture.admin, overdue);
        assertEquals(200, empty.statusCode(), empty.body());
        var date = java.time.LocalDate.parse(json.readTree(empty.body()).path("businessDate").asText());
        assertEquals(403, get(fixture.employee, overdue).statusCode());
        assertEquals(0, json.readTree(empty.body()).path("total").asInt());
        var schedule = db.queryForMap("""
                SELECT CAST(due_date AS CHAR) AS due_date,due_at,due_timezone
                FROM fams_scrap_disposition WHERE request_id=?
                """, Long.parseLong(id));
        var zone = java.time.ZoneId.of(schedule.get("due_timezone").toString());
        assertEquals(date.plusDays(30).toString(), schedule.get("due_date"));
        assertEquals(date.plusDays(31).atStartOfDay(zone).toInstant(),
                ((java.time.LocalDateTime) schedule.get("due_at")).toInstant(java.time.ZoneOffset.UTC));
        db.update("UPDATE fams_scrap_disposition SET due_date=? WHERE request_id=?", date.minusDays(1), Long.parseLong(id));
        assertEquals(0, json.readTree(get(fixture.admin, overdue).body()).path("total").asInt());
        db.update("UPDATE fams_scrap_disposition SET due_at=? WHERE request_id=?",
                java.sql.Timestamp.from(java.time.Instant.now().minusSeconds(60)), Long.parseLong(id));
        var overduePage = json.readTree(get(fixture.admin, overdue + "?page=1&pageSize=1").body());
        assertEquals(1, overduePage.path("total").asInt());
        assertEquals(id, overduePage.path("items").get(0).path("id").asText());
        assertEquals(date.minusDays(1).toString(), overduePage.path("items").get(0).path("disposition").path("due_date").asText());
        assertEquals(0, json.readTree(get(fixture.admin, overdue + "?page=2&pageSize=1").body()).path("items").size());
        assertEquals(1, json.readTree(get(fixture.warehouse, overdue).body()).path("total").asInt());
        assertEquals(0, json.readTree(get(fixture.otherWarehouse, overdue).body()).path("total").asInt());

        var before = db.queryForMap("SELECT * FROM fams_scrap_request WHERE id=?", Long.parseLong(id));
        String key = UUID.randomUUID().toString();
        assertEquals(403, upload(fixture.otherWarehouse, id, "disposition", 0, key).statusCode());
        var uploaded = upload(fixture.warehouse, id, "disposition", 0, key);
        assertEquals(200, uploaded.statusCode(), uploaded.body());
        assertEquals(uploaded.body(), upload(fixture.warehouse, id, "disposition", 0, key).body());
        assertEquals(before, db.queryForMap("SELECT * FROM fams_scrap_request WHERE id=?", Long.parseLong(id)));
        assertEquals(1L, db.queryForObject("SELECT version FROM fams_scrap_disposition WHERE request_id=?", Long.class, Long.parseLong(id)));
        var capabilities = json.readTree(get(fixture.warehouse, "/" + id + "/attachment-capabilities").body());
        org.junit.jupiter.api.Assertions.assertTrue(capabilities.path("canUploadDisposition").asBoolean());
        org.junit.jupiter.api.Assertions.assertFalse(capabilities.path("canRead").asBoolean());
        var extra = upload(fixture.warehouse, id, "disposition", 1, UUID.randomUUID().toString());
        assertEquals(200, extra.statusCode(), extra.body());
        String unused = json.readTree(extra.body()).path("objectId").asText();
        var complete = json.createObjectNode().put("requestVersion", 4).put("ownershipVersion", 1)
                .put("observedCode", "REP-ASSET-951020").put("method", "待处置保管")
                .put("recipient", "现场处置对象").put("operatorEmployeeId", "951003").put("operatorVersion", 0)
                .put("occurredAt", java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString());
        String object = json.readTree(uploaded.body()).path("objectId").asText();
        complete.putArray("evidenceObjectIds").add(object);
        String action = "disposition/complete", completeKey = UUID.randomUUID().toString();
        String body = json.writeValueAsString(complete);
        assertEquals(403, write(fixture.otherWarehouse, id, action, 2, completeKey, body).statusCode());
        assertEquals(403, write(fixture.warehouse, id, action, 2, completeKey, body).statusCode());
        grantField(951003, "WAREHOUSE_OPERATOR");
        assertEquals(409, write(fixture.warehouse, id, action, 0, completeKey, body).statusCode());
        assertEquals(409, write(fixture.warehouse, id, action, 2, completeKey,
                body.replace(object, UUID.randomUUID().toString())).statusCode());
        assertEquals(409, write(fixture.warehouse, id, action, 2, completeKey,
                body.replace("REP-ASSET-951020", "WRONG-ORIGINAL")).statusCode());
        assertEquals(200, get(fixture.warehouse, "/" + id + "/execution-catalog/employee").statusCode());
        assertEquals(403, get(fixture.otherWarehouse, "/" + id + "/execution-catalog/employee").statusCode());
        var asset = db.queryForMap("SELECT * FROM fams_asset WHERE id=951020");
        var pending = db.queryForMap("SELECT * FROM fams_scrap_disposition WHERE request_id=?", Long.parseLong(id));
        db.execute("CREATE TRIGGER owned_scrap_audit_failure BEFORE INSERT ON fams_audit_event"
                + " FOR EACH ROW BEGIN IF NEW.action='SCRAP_DISPOSITION_COMPLETED' THEN SIGNAL"
                + " SQLSTATE '45000' SET MESSAGE_TEXT='owned disposition audit failure'; END IF; END");
        assertEquals(500, write(fixture.warehouse, id, action, 2, completeKey, body).statusCode());
        db.execute("DROP TRIGGER owned_scrap_audit_failure");
        assertEquals(pending, db.queryForMap("SELECT * FROM fams_scrap_disposition WHERE request_id=?", Long.parseLong(id)));
        assertEquals("OPEN", db.queryForObject("SELECT todo_status FROM fams_todo WHERE business_type='SCRAP'"
                + " AND business_id=? AND todo_type='DISPOSITION'", String.class, Long.parseLong(id)));
        var closed = write(fixture.warehouse, id, action, 2, completeKey, body);
        assertEquals(200, closed.statusCode(), closed.body());
        assertEquals("DISPOSED", json.readTree(closed.body()).path("status").asText());
        assertEquals(0, json.readTree(get(fixture.admin, overdue).body()).path("total").asInt());
        assertEquals(3, json.readTree(closed.body()).path("version").asInt());
        assertEquals(closed.body(), write(fixture.warehouse, id, action, 2, completeKey, body).body());
        assertEquals(409, write(fixture.warehouse, id, action, 2, completeKey,
                body.replace("现场处置对象", "另一处置对象")).statusCode());
        assertEquals(409, write(fixture.warehouse, id, action, 3, UUID.randomUUID().toString(), body).statusCode());
        assertEquals(before, db.queryForMap("SELECT * FROM fams_scrap_request WHERE id=?", Long.parseLong(id)));
        assertEquals(asset, db.queryForMap("SELECT * FROM fams_asset WHERE id=951020"));
        assertEquals("CLOSED", db.queryForObject("SELECT todo_status FROM fams_todo WHERE business_type='SCRAP'"
                + " AND business_id=? AND todo_type='DISPOSITION'", String.class, Long.parseLong(id)));
        String path = "/" + id + "/attachments/disposition";
        assertEquals(403, get(fixture.employee, path).statusCode());
        var files = json.readTree(get(fixture.warehouse, path).body());
        assertEquals(2, files.size());
        for (var file : files) {
            String fileId = file.path("objectId").asText();
            assertTrue(List.of(object, unused).contains(fileId));
            assertTrue(file.path("usedForCompletion").isBoolean());
            assertEquals(object.equals(fileId), file.path("usedForCompletion").asBoolean());
        }
        db.update("UPDATE fams_scrap_disposition SET completion_snapshot_json="
                + "JSON_REMOVE(completion_snapshot_json,'$.facts.evidenceObjectIds') WHERE request_id=?", Long.parseLong(id));
        var historical = get(fixture.warehouse, path);
        assertEquals(200, historical.statusCode(), historical.body());
        assertTrue(!historical.body().contains("usedForCompletion"));
        String publicDetail = get(fixture.employee, "/" + id).body();
        assertEquals("现场处置对象", json.readTree(publicDetail).path("disposition").path("completion").path("recipient").asText());
        org.junit.jupiter.api.Assertions.assertFalse(publicDetail.contains(object));
        assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM fams_audit_event WHERE resource_type='SCRAP_DISPOSITION'"
                + " AND resource_id=? AND action='SCRAP_DISPOSITION_COMPLETED'", Long.class, Long.parseLong(id)));

    }

    private void grantField(long account, String role) {
        db.update("INSERT INTO fams_account_authorization(id,account_id,role_code,generation_no,authorization_status,"
                + "change_reason,created_at) VALUES (?,?,?,1,'ACTIVE','owned scrap field grant',NOW(3))", account, account, role);
        db.update("INSERT INTO fams_account_field_permission(authorization_id,permission_code,granted_at)"
                + " VALUES (?,'SCRAP_ATTACHMENT',NOW(3))", account);
    }

    private String scrapId() throws Exception {
        var submitted = submit(fixture.employee, UUID.randomUUID().toString(), INPUT);
        assertEquals(200, submitted.statusCode(), submitted.body());
        return new tools.jackson.databind.ObjectMapper().readTree(submitted.body()).path("id").asText();
    }

    private String approval() {
        return "{\"assetVersion\":1,\"lockVersion\":0,\"result\":\"APPROVE\","
                + "\"reason\":\"已核对原机和报废依据\",\"approvedDisposition\":\"待处置保管\"}";
    }

    private byte[] png() {
        return java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a0WQAAAAASUVORK5CYII=");
    }

    private HttpResponse<String> upload(Session session, String id, String kind, long version, String key) throws Exception {
        String boundary = "owned-scrap-" + UUID.randomUUID();
        var bytes = new java.io.ByteArrayOutputStream();
        bytes.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"evidence.png\"\r\n"
                + "Content-Type: image/png\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        bytes.write(png());
        bytes.write(("\r\n--" + boundary + "--\r\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/scrap-requests/"
                + id + "/attachments/" + kind)).header("Cookie", session.cookie()).header("X-CSRF-Token", session.csrf())
                .header("If-Match-Version", Long.toString(version)).header("Idempotency-Key", key)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(bytes.toByteArray())).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(Session session, String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(
                "http://127.0.0.1:" + port + "/api/v1/scrap-requests" + path))
                .header("Cookie", session.cookie()).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> write(Session session, String id, String action, long version,
            String key, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/api/v1/scrap-requests/" + id + "/" + action))
                .header("Content-Type", "application/json").header("Cookie", session.cookie())
                .header("X-CSRF-Token", session.csrf()).header("Idempotency-Key", key)
                .header("If-Match-Version", Long.toString(version))
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> submit(Session session, String key, String input) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/scrap-requests"))
                .header("Content-Type", "application/json")
                .header("Cookie", session.cookie())
                .header("X-CSRF-Token", session.csrf())
                .header("Idempotency-Key", key)
                .POST(HttpRequest.BodyPublishers.ofString(input))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
