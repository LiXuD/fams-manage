package com.fams.inbound;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fams.reminder.BusinessReminderService;
import com.fams.reminder.DutyEscalationService;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(classes = InboundHttpTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.profiles.active=fams-product",
            "spring.flyway.locations=classpath:db/migration/d6_04",
            "fams.security.idempotency-hmac-key=test-idempotency-hmac-key-0123456789abcdef",
            "fams.security.employee-phone-key=test-phone-key-0123456789abcdef-extra"
        })
@EnabledIfSystemProperty(named = "d6.07.inbound.runtime", matches = "true")
class InboundHttpTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PASSWORD = "correct-horse-battery-staple";
    private final HttpClient http = HttpClient.newHttpClient();

    @Value("${local.server.port}") int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired BusinessReminderService reminders;
    @Autowired DutyEscalationService escalations;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> required("D6_07_TEST_DATASOURCE_URL"));
        registry.add("spring.datasource.username", () -> required("D6_07_TEST_DATASOURCE_USERNAME"));
        registry.add("spring.datasource.password", () -> required("D6_07_TEST_DATASOURCE_PASSWORD"));
    }

    private void sharedApprovalPoolTracksBusinessStatesAndFirstDecisionWins() throws Exception {
        jdbc.update("INSERT INTO fams_account_role (account_id,role_code,granted_at)"
                + " VALUES (2,'WAREHOUSE_OPERATOR',NOW(3))");
        jdbc.update("UPDATE fams_system_account SET authorization_version=authorization_version+1 WHERE id=2");
        Session creator = login("creator");
        Session firstAdmin = login("admin");
        Session secondAdmin = login("other");
        String base = "/api/v1/workbench/approvals";
        String execution = "/api/v1/workbench/execution?businessType=INBOUND";
        assertStatus(403, call("GET", execution, null, firstAdmin, Map.of()));
        assertStatus(403, call("GET", base, null, creator, Map.of()));
        assertStatus(400, call("GET", base + "?businessType=UNKNOWN", null, firstAdmin, Map.of()));
        JsonNode asset = JSON.readTree(assertStatus(201, call("POST", "/api/v1/assets", """
                {"name":"Desk","category":{"id":"1","version":0},
                 "organization":{"id":"1","version":0},"model":"M1","unit":"piece"}
                """, creator, headers(creator, 301, null))).body());
        HttpResponse<String> created = assertStatus(201, call("POST", "/api/v1/inbound-receipts", """
                {"businessDate":"2026-09-24","items":[{"asset":{"id":"%s","version":0},
                 "targetWarehouse":{"id":"1","version":0},"targetLocation":{"id":"1","version":0}}]}
                """.formatted(asset.path("id").asText()), creator, headers(creator, 302, null)));
        JsonNode draft = JSON.readTree(created.body());
        String id = draft.path("id").asText();
        String receipt = "/api/v1/inbound-receipts/" + id;
        assertTrue(queueEntry(base + "?businessType=INBOUND", firstAdmin, id).isEmpty());
        assertTrue(queueEntry(execution + "&queue=ALL", creator, id).isEmpty());

        assertStatus(200, call("POST", receipt + "/submit", null, creator, headers(creator, 303, 0L)));
        String pending = base + "?queue=PENDING&businessType=INBOUND";
        var first = queueEntry(pending, firstAdmin, id).orElseThrow();
        assertEquals(first, queueEntry(pending, secondAdmin, id).orElseThrow());
        assertEquals("PENDING_ADMIN_DECISION", first.path("status").asText());
        assertStatus(404, call("GET", receipt, null, secondAdmin, Map.of()));
        assertStatus(200, call("GET", receipt + "?approvalView=true", null, secondAdmin, Map.of()));
        assertStatus(403, call("GET", receipt + "?approvalView=true", null, creator, Map.of()));
        assertEquals(0, approvals(base + "?queue=PENDING&businessType=TRANSFER", firstAdmin).size());

        assertStatus(200, call("POST", receipt + "/decision", "{\"decision\":\"APPROVED\"}", firstAdmin,
                headers(firstAdmin, 304, 1L)));
        assertStatus(409, call("POST", receipt + "/decision", "{\"decision\":\"REJECTED\",\"reason\":\"Second\"}",
                secondAdmin, headers(secondAdmin, 305, 1L)));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM fams_inbound_decision WHERE receipt_id=?", Integer.class, id));
        assertTrue(queueEntry(pending, secondAdmin, id).isEmpty());
        assertTrue(queueEntry(base + "?queue=PROCESSING&businessType=INBOUND", secondAdmin, id).isPresent());

        var waiting = queueEntry(execution + "&queue=UNCLAIMED", creator, id).orElseThrow();
        assertEquals(id, waiting.path("businessId").asText());
        assertEquals("CLAIM", waiting.path("action").asText());
        assertTrue(waiting.path("processorAccountId").isNull());
        assertEquals(waiting, queueEntry(execution + "&queue=UNCLAIMED", secondAdmin, id).orElseThrow());
        assertStatus(200, call("GET", receipt, null, secondAdmin, Map.of()));
        assertEquals(0, ownershipCount(id));
        assertStatus(200, call("POST", receipt + "/claim", null, creator, headers(creator, 306, 2L)));
        var mine = queueEntry(execution + "&queue=MINE", creator, id).orElseThrow();
        assertEquals("CONTINUE", mine.path("action").asText());
        assertEquals("1", mine.path("processorAccountId").asText());
        assertEquals("creator", mine.path("processorName").asText());
        assertTrue(queueEntry(execution + "&queue=UNCLAIMED", creator, id).isEmpty());
        assertTrue(queueEntry(execution + "&queue=MINE", secondAdmin, id).isEmpty());
        var elsewhere = queueEntry(execution + "&queue=ALL", secondAdmin, id).orElseThrow();
        assertEquals("VIEW", elsewhere.path("action").asText());
        assertEquals("EXECUTION", elsewhere.path("stage").asText());
        String assistance = "/api/v1/workbench/execution/INBOUND/" + id + "/assistance?processorAccountId=1";
        assertStatus(403, call("POST", assistance, null, firstAdmin, headers(firstAdmin, 310, null)));
        assertStatus(403, call("POST", assistance, null, secondAdmin, Map.of()));
        assertStatus(409, call("POST", assistance, null, creator, headers(creator, 311, null)));
        assertStatus(409, call("POST", assistance.replace("Id=1", "Id=2"), null,
                secondAdmin, headers(secondAdmin, 312, null)));
        assertStatus(204, call("POST", assistance, null, secondAdmin, headers(secondAdmin, 313, null)));
        assertStatus(204, call("POST", assistance, null, secondAdmin, headers(secondAdmin, 314, null)));
        String assistanceTodos = "/api/v1/workbench/todos?stage=EXECUTION_ASSISTANCE&scope=";
        var todo = approvals(assistanceTodos + "ASSET_ADMIN", firstAdmin).get(0);
        assertEquals(id, todo.path("businessId").asText());
        assertEquals(0, approvals(assistanceTodos + "WAREHOUSE_OPERATOR", creator).size());
        assertEquals(1, count("SELECT COUNT(*) FROM fams_todo WHERE todo_type='EXECUTION_ASSISTANCE'"));
        String resolve = "/api/v1/workbench/execution-assistance/" + todo.path("id").asText() + "/resolved";
        assertStatus(403, call("PUT", resolve, null, creator, headers(creator, 316, null)));
        assertStatus(204, call("PUT", resolve, null, firstAdmin, headers(firstAdmin, 317, null)));
        assertStatus(204, call("PUT", resolve, null, firstAdmin, headers(firstAdmin, 318, null)));
        assertEquals(0, approvals(assistanceTodos + "ASSET_ADMIN", firstAdmin).size());
        assertEquals(1, ownershipCount(id));
        assertStatus(409, call("POST", receipt + "/claim", null, secondAdmin, headers(secondAdmin, 308, 2L)));
        String item = draft.path("items").get(0).path("id").asText();
        String accepted = "{\"assetVersion\":1,\"lockVersion\":0,\"observedAssetCode\":\""
                + asset.path("assetCode").asText() + "\"}";
        assertStatus(200, call("POST", receipt + "/items/" + item + "/accept", accepted,
                creator, headers(creator, 307, 3L)));
        assertTrue(queueEntry(base + "?queue=HISTORY&businessType=INBOUND", firstAdmin, id).isPresent());
        assertTrue(queueEntry(execution + "&queue=MINE", creator, id).isEmpty());
        var terminal = queueEntry(execution + "&queue=ALL", creator, id).orElseThrow();
        assertEquals("TERMINAL", terminal.path("stage").asText());
        assertEquals("VIEW", terminal.path("action").asText());
        assertStatus(409, call("POST", assistance, null, secondAdmin, headers(secondAdmin, 315, null)));
    }

    private JsonNode approvals(String path, Session session) throws Exception {
        var response = assertStatus(200, call("GET", path, null, session, Map.of()));
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
        return JSON.readTree(response.body()).path("items");
    }

    private java.util.Optional<JsonNode> queueEntry(String path, Session caller, String receiptId) throws Exception {
        return approvals(path + "&pageSize=100", caller).valueStream()
                .filter(row -> receiptId.equals(row.path("businessId").asText())).findFirst();
    }

    private int ownershipCount(String receiptId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM fams_inbound_processing_ownership WHERE receipt_id=?",
                Integer.class, receiptId);
    }

    @Test
    void inboundRequiresAdminDecisionAndExclusiveWarehouseAcceptance() throws Exception {
        seed();
        Session creator = login("creator");
        Session other = login("other");
        Session admin = login("admin");
        for (Session selector : List.of(creator, admin)) {
            JsonNode organizations = JSON.readTree(assertStatus(200, call("GET",
                    "/api/v1/organizations/active-references", null, selector, Map.of())).body());
            assertEquals("1", organizations.path("items").get(0).path("id").asText());
        }
        assertStatus(403, call("GET", "/api/v1/organizations/active-references",
                null, login("employee"), Map.of()));
        assertStatus(404, call("GET", "/api/v1/inbound-receipts/99999",
                null, creator, Map.of()));
        assertStatus(404, call("POST", "/api/v1/inbound-receipts/99999/submit",
                null, creator, headers(creator, 91, 0L)));
        String assetBody = """
                {"name":"Desk","category":{"id":"1","version":0},
                 "organization":{"id":"1","version":0},"model":"M1","unit":"piece"}
                """;
        JsonNode asset = JSON.readTree(assertStatus(201, call("POST", "/api/v1/assets",
                assetBody, creator, headers(creator, 1, null))).body());
        String assetId = asset.path("id").asText();
        String draftBody = """
                {"businessDate":"2026-09-24","items":[{"asset":{"id":"%s","version":0},
                 "targetWarehouse":{"id":"1","version":0},
                 "targetLocation":{"id":"1","version":0}}]}
                """.formatted(assetId);
        HttpResponse<String> created = assertStatus(201, call("POST", "/api/v1/inbound-receipts",
                draftBody, creator, headers(creator, 2, null)));
        JsonNode receipt = JSON.readTree(created.body());
        String receiptId = receipt.path("id").asText();
        String itemId = receipt.path("items").get(0).path("id").asText();
        assertEquals("DRAFT", receipt.path("status").asText());
        assertEquals(created.body(), call("POST", "/api/v1/inbound-receipts", draftBody,
                creator, headers(creator, 2, null)).body());
        assertStatus(409, call("POST", "/api/v1/inbound-receipts",
                draftBody.replace("2026-09-24", "2026-09-25"),
                creator, headers(creator, 2, null)));
        assertEquals(1, JSON.readTree(assertStatus(200, call("GET", "/api/v1/inbound-receipts",
                null, creator, Map.of())).body()).path("total").asInt());
        assertEquals(0, JSON.readTree(assertStatus(200, call("GET", "/api/v1/inbound-receipts",
                null, admin, Map.of())).body()).path("total").asInt());
        assertStatus(400, call("GET", "/api/v1/inbound-receipts?status=UNKNOWN",
                null, creator, Map.of()));
        assertStatus(409, call("POST", "/api/v1/inbound-receipts",
                draftBody.replace("}]}", "},{\"asset\":{\"id\":\"" + assetId
                        + "\",\"version\":0}}]}"), creator, headers(creator, 30, null)));
        assertStatus(409, call("POST", "/api/v1/inbound-receipts",
                draftBody.replace("\"asset\":{\"id\":\"" + assetId + "\",\"version\":0}",
                        "\"asset\":{\"id\":\"" + assetId + "\",\"version\":99}"),
                creator, headers(creator, 31, null)));
        assertStatus(404, call("GET", "/api/v1/inbound-receipts/" + receiptId,
                null, other, Map.of()));
        assertStatus(409, call("PATCH", "/api/v1/inbound-receipts/" + receiptId,
                "{}", other, headers(other, 90, 0L)));
        assertStatus(403, call("POST", "/api/v1/inbound-receipts/" + receiptId + "/decision",
                "{\"decision\":\"APPROVED\"}", creator, headers(creator, 3, 0L)));

        receipt = JSON.readTree(assertStatus(200, call("POST", "/api/v1/inbound-receipts/"
                + receiptId + "/submit", null, creator, headers(creator, 4, 0L))).body());
        assertEquals("PENDING_ADMIN_DECISION", receipt.path("status").asText());
        assertEquals("PENDING_ADMIN_DECISION", JSON.readTree(assertStatus(200, call("POST",
                "/api/v1/inbound-receipts/" + receiptId + "/submit", null,
                creator, headers(creator, 4, 0L))).body()).path("status").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM fams_asset_business_lock WHERE released_at IS NULL"));
        assertStatus(409, call("POST", "/api/v1/inbound-receipts/" + receiptId + "/claim",
                null, other, headers(other, 5, 1L)));
        receipt = JSON.readTree(assertStatus(200, call("POST", "/api/v1/inbound-receipts/"
                + receiptId + "/decision", "{\"decision\":\"APPROVED\"}", admin,
                headers(admin, 6, 1L))).body());
        assertEquals("WAITING_WAREHOUSE_CLAIM", receipt.path("status").asText());
        assertEquals("WAITING_WAREHOUSE_CLAIM", JSON.readTree(assertStatus(200, call("POST",
                "/api/v1/inbound-receipts/" + receiptId + "/decision",
                "{\"decision\":\"APPROVED\"}", admin, headers(admin, 6, 1L))).body())
                .path("status").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM fams_inbound_decision"));
        assertStatus(409, call("POST", "/api/v1/inbound-receipts/" + receiptId + "/decision",
                "{\"decision\":\"REJECTED\",\"reason\":\"No\"}", admin,
                headers(admin, 7, 1L)));
        receipt = JSON.readTree(assertStatus(200, call("POST", "/api/v1/inbound-receipts/"
                + receiptId + "/claim", null, creator, headers(creator, 8, 2L))).body());
        assertEquals("WAREHOUSE_PROCESSING", receipt.path("status").asText());
        assertEquals("WAREHOUSE_PROCESSING", JSON.readTree(assertStatus(200, call("POST",
                "/api/v1/inbound-receipts/" + receiptId + "/claim", null,
                creator, headers(creator, 8, 2L))).body()).path("status").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM fams_inbound_processing_ownership"));
        assertStatus(409, call("POST", "/api/v1/inbound-receipts/" + receiptId
                + "/items/" + itemId + "/accept",
                "{\"assetVersion\":1,\"lockVersion\":0,\"observedAssetCode\":\"WRONG\"}",
                other, headers(other, 9, 3L)));
        assertStatus(409, call("POST", "/api/v1/inbound-receipts/" + receiptId
                + "/items/" + itemId + "/accept",
                "{\"assetVersion\":1,\"lockVersion\":0,\"observedAssetCode\":\"WRONG\"}",
                creator, headers(creator, 11, 3L)));
        assertEquals(0, count("SELECT COUNT(*) FROM fams_inbound_acceptance"));
        assertEquals(1, count("SELECT COUNT(*) FROM fams_asset_business_lock WHERE released_at IS NULL"));
        String acceptBody = "{\"assetVersion\":1,\"lockVersion\":0,\"observedAssetCode\":\""
                + asset.path("assetCode").asText() + "\"}";
        JsonNode accepted = JSON.readTree(assertStatus(200, call("POST", "/api/v1/inbound-receipts/"
                + receiptId + "/items/" + itemId + "/accept", acceptBody,
                creator, headers(creator, 10, 3L))).body());
        assertEquals("COMPLETED", accepted.path("receipt").path("status").asText());
        assertEquals("COMPLETED", JSON.readTree(assertStatus(200, call("POST",
                "/api/v1/inbound-receipts/" + receiptId + "/items/" + itemId + "/accept",
                acceptBody, creator, headers(creator, 10, 3L))).body())
                .path("receipt").path("status").asText());
        assertEquals("IN_STOCK", accepted.path("asset").path("lifecycle").asText());
        assertEquals("STORAGE", accepted.path("asset").path("currentCustody")
                .path("custodyType").asText());
        assertEquals(0, count("SELECT COUNT(*) FROM fams_asset_business_lock WHERE released_at IS NULL"));
        assertEquals(1, count("SELECT COUNT(*) FROM fams_inbound_acceptance"));
        assertEquals(0, count("SELECT COUNT(*) FROM fams_todo WHERE closed_at IS NULL"));

        JsonNode second = JSON.readTree(assertStatus(201, call("POST", "/api/v1/assets",
                assetBody.replace("Desk", "Chair"), creator, headers(creator, 12, null))).body());
        String secondBody = """
                {"businessDate":"2026-09-24","items":[{"asset":{"id":"%s","version":0},
                 "targetWarehouse":{"id":"1","version":0},
                 "targetLocation":{"id":"1","version":0}}]}
                """.formatted(second.path("id").asText());
        JsonNode rejected = JSON.readTree(assertStatus(201, call("POST",
                "/api/v1/inbound-receipts", secondBody, creator,
                headers(creator, 13, null))).body());
        String rejectedId = rejected.path("id").asText();
        assertStatus(200, call("POST", "/api/v1/inbound-receipts/" + rejectedId + "/submit",
                null, creator, headers(creator, 14, 0L)));
        JsonNode rejection = JSON.readTree(assertStatus(200, call("POST",
                "/api/v1/inbound-receipts/" + rejectedId + "/decision",
                "{\"decision\":\"REJECTED\",\"reason\":\"Wrong delivery\"}", admin,
                headers(admin, 15, 1L))).body());
        assertEquals("REJECTED", rejection.path("status").asText());
        assertEquals(0, count("SELECT COUNT(*) FROM fams_asset_business_lock WHERE released_at IS NULL"));
        assertEquals("DRAFT", JSON.readTree(assertStatus(200, call("GET", "/api/v1/assets/"
                + second.path("id").asText(), null, creator, Map.of())).body())
                .path("cardStage").asText());
        assertEquals(0, count("SELECT COUNT(*) FROM fams_todo WHERE closed_at IS NULL"));

        JsonNode thirdAsset = JSON.readTree(assertStatus(201, call("POST", "/api/v1/assets",
                assetBody.replace("Desk", "Monitor"), creator, headers(creator, 16, null))).body());
        String thirdBody = """
                {"businessDate":"2026-09-24","items":[{"asset":{"id":"%s","version":0},
                 "targetWarehouse":{"id":"1","version":0},
                 "targetLocation":{"id":"1","version":0}}]}
                """.formatted(thirdAsset.path("id").asText());
        JsonNode third = JSON.readTree(assertStatus(201, call("POST", "/api/v1/inbound-receipts",
                thirdBody, creator, headers(creator, 17, null))).body());
        String thirdId = third.path("id").asText();
        JsonNode updated = JSON.readTree(assertStatus(200, call("PATCH",
                "/api/v1/inbound-receipts/" + thirdId,
                "{\"notes\":\"Counted\",\"businessDate\":\"2026-09-25\"}",
                creator, headers(creator, 18, 0L))).body());
        assertEquals(1, updated.path("version").asInt());
        assertEquals("2026-09-25", updated.path("snapshot").path("businessDate").asText());
        assertStatus(409, call("PATCH", "/api/v1/inbound-receipts/" + thirdId,
                "{\"notes\":\"Stale\"}", creator, headers(creator, 19, 0L)));
        JsonNode cancelled = JSON.readTree(assertStatus(200, call("POST",
                "/api/v1/inbound-receipts/" + thirdId + "/cancel",
                "{\"reason\":\"Duplicate order\"}", creator, headers(creator, 20, 1L))).body());
        assertEquals("CANCELLED", cancelled.path("status").asText());
        assertEquals(0, count("SELECT COUNT(*) FROM fams_asset_business_lock WHERE released_at IS NULL"));

        JsonNode fourthAsset = JSON.readTree(assertStatus(201, call("POST", "/api/v1/assets",
                assetBody.replace("Desk", "Printer"), creator, headers(creator, 21, null))).body());
        String fourthBody = secondBody.replace("\"asset\":{\"id\":\""
                + second.path("id").asText() + "\"", "\"asset\":{\"id\":\""
                + fourthAsset.path("id").asText() + "\"");
        JsonNode fourth = JSON.readTree(assertStatus(201, call("POST", "/api/v1/inbound-receipts",
                fourthBody, creator, headers(creator, 22, null))).body());
        String fourthId = fourth.path("id").asText();
        assertStatus(200, call("POST", "/api/v1/inbound-receipts/" + fourthId + "/submit",
                null, creator, headers(creator, 23, 0L)));
        assertEquals(1, count("SELECT COUNT(*) FROM fams_asset_business_lock WHERE released_at IS NULL"));
        assertEquals("CANCELLED", JSON.readTree(assertStatus(200, call("POST",
                "/api/v1/inbound-receipts/" + fourthId + "/cancel",
                "{\"reason\":\"Delivery cancelled\"}", creator,
                headers(creator, 24, 1L))).body()).path("status").asText());
        assertEquals(0, count("SELECT COUNT(*) FROM fams_asset_business_lock WHERE released_at IS NULL"));
        assertEquals("DRAFT", JSON.readTree(assertStatus(200, call("GET", "/api/v1/assets/"
                + fourthAsset.path("id").asText(), null, creator, Map.of())).body())
                .path("cardStage").asText());

        JsonNode fifth = JSON.readTree(assertStatus(201, call("POST", "/api/v1/assets",
                assetBody.replace("Desk", "Mouse"), creator, headers(creator, 25, null))).body());
        JsonNode sixth = JSON.readTree(assertStatus(201, call("POST", "/api/v1/assets",
                assetBody.replace("Desk", "Keyboard"), creator, headers(creator, 26, null))).body());
        String manyBody = """
                {"businessDate":"2026-09-24","defaultTargetWarehouse":{"id":"1","version":0},
                 "defaultTargetLocation":{"id":"1","version":0},"items":[
                 {"asset":{"id":"%s","version":0}},{"asset":{"id":"%s","version":0}}]}
                """.formatted(fifth.path("id").asText(), sixth.path("id").asText());
        JsonNode many = JSON.readTree(assertStatus(201, call("POST", "/api/v1/inbound-receipts",
                manyBody, creator, headers(creator, 27, null))).body());
        jdbc.update("UPDATE fams_location SET status='DISABLED' WHERE id=1");
        assertStatus(409, call("POST", "/api/v1/inbound-receipts/" + many.path("id").asText()
                + "/submit", null, creator, headers(creator, 28, 0L)));
        assertEquals(0, count("SELECT COUNT(*) FROM fams_asset_business_lock WHERE released_at IS NULL"));
        assertEquals(0, count("SELECT COUNT(*) FROM fams_asset WHERE card_stage='PENDING_INBOUND'"));
        jdbc.update("UPDATE fams_location SET status='ACTIVE' WHERE id=1");
        assertEquals("PENDING_ADMIN_DECISION", JSON.readTree(assertStatus(200, call("POST",
                "/api/v1/inbound-receipts/" + many.path("id").asText() + "/submit",
                null, creator, headers(creator, 28, 0L))).body()).path("status").asText());
        assertEquals(2, count("SELECT COUNT(*) FROM fams_asset_business_lock WHERE released_at IS NULL"));
        assertEquals(2, count("SELECT COUNT(*) FROM fams_asset WHERE card_stage='PENDING_INBOUND'"));
        assertEquals(2, JSON.readTree(assertStatus(200, call("GET", "/api/v1/inbound-receipts?"
                + "status=PENDING_ADMIN_DECISION", null, admin, Map.of())).body())
                .path("items").get(0).path("items").size());
        assertTrue(count("SELECT COUNT(*) FROM fams_audit_event") >= 5);
        exerciseMultiExecution(many, creator, other, admin);
        exerciseDraftValidation(thirdBody, thirdAsset, asset, creator, other, admin);
        exerciseConcurrentClaim(assetBody, creator, other, admin);
        exerciseConcurrentReplay(assetBody, creator);
        exerciseConcurrentDecision(assetBody, creator, admin);
        sharedApprovalPoolTracksBusinessStatesAndFirstDecisionWins();
        verifyAdministratorRoleRestoresOriginalApprovalAndLeavesExecutionIntact(assetBody, creator);
    }

    private void verifyAdministratorRoleRestoresOriginalApprovalAndLeavesExecutionIntact(
            String assetBody, Session creator) throws Exception {
        jdbc.update("INSERT INTO fams_account_role (account_id,role_code,granted_at)"
                + " VALUES (4,'SYSTEM_ADMIN',NOW(3))");
        jdbc.update("UPDATE fams_system_account SET authorization_version=authorization_version+1 WHERE id=4");
        Session system = login("employee");
        Session admin = login("admin");
        Session other = login("other");
        String approvalBody = "{\"decision\":\"APPROVED\"}";
        var processing = submitForRoleRecovery(creator, assetBody, 401);
        String executingId = processing.path("id").asText();
        String executingPath = "/api/v1/inbound-receipts/" + executingId;
        var approved = JSON.readTree(assertStatus(200, call("POST", executingPath + "/decision",
                approvalBody, admin, headers(admin, 404, processing.path("version").asLong()))).body());
        assertStatus(200, call("POST", executingPath + "/claim", null, creator,
                headers(creator, 405, approved.path("version").asLong())));

        var pending = submitForRoleRecovery(creator, assetBody, 406);
        String pendingId = pending.path("id").asText();
        String pendingPath = "/api/v1/inbound-receipts/" + pendingId;
        jdbc.update("UPDATE fams_inbound_receipt SET admin_decision_due_at=NOW(3)-INTERVAL 8 DAY WHERE id=?", pendingId);
        reminders.scan();
        String pool = "/api/v1/workbench/approvals?queue=PENDING&businessType=INBOUND";
        var beforeApproval = queueEntry(pool, admin, pendingId).orElseThrow();
        var previousTodos = jdbc.queryForList("""
                SELECT id,business_id,todo_status,opened_at,closed_at,assignee_account_id
                FROM fams_todo WHERE business_type='INBOUND' AND business_id IN (?,?) ORDER BY id
                """, pendingId, executingId);
        var previousReminders = jdbc.queryForList("""
                SELECT id,reminder_type,reminder_business_date,created_at FROM fams_business_reminder
                WHERE business_type='INBOUND' AND business_id=? ORDER BY id
                """, pendingId);
        assertFalse(previousReminders.isEmpty());
        var previousLocks = jdbc.queryForList("""
                SELECT id,asset_id,business_id,lock_version,released_at FROM fams_asset_business_lock
                WHERE business_type='INBOUND' AND business_id IN (?,?) ORDER BY id
                """, pendingId, executingId);
        assertEquals(2, previousLocks.size());
        var previousOwner = jdbc.queryForMap("""
                SELECT id,processor_account_id,ownership_version FROM fams_inbound_processing_ownership
                WHERE receipt_id=? AND archived_at IS NULL
                """, executingId);
        var receiptFacts = jdbc.queryForList("""
                SELECT id,receipt_status,version,admin_decision_due_at FROM fams_inbound_receipt
                WHERE id IN (?,?) ORDER BY id
                """, pendingId, executingId);

        String role = "{\"role\":\"ASSET_ADMIN\",\"reason\":\"Development role recovery\"}";
        String accounts = "/api/v1/system-accounts/";
        long otherVersion = jdbc.queryForObject("SELECT version FROM fams_system_account WHERE id=2", Long.class);
        long adminVersion = jdbc.queryForObject("SELECT version FROM fams_system_account WHERE id=3", Long.class);
        assertStatus(200, call("POST", accounts + "2/roles/revoke", role, system,
                headers(system, 409, otherVersion)));
        assertStatus(200, call("POST", accounts + "3/roles/revoke", role, system,
                headers(system, 410, adminVersion)));
        assertStatus(401, call("GET", pool, null, admin, Map.of()));
        assertStatus(401, call("GET", pool, null, other, Map.of()));
        assertStatus(403, call("GET", pool, null, system, Map.of()));
        assertStatus(403, call("POST", pendingPath + "/decision", approvalBody, system,
                headers(system, 411, pending.path("version").asLong())));

        String anomalies = "/api/v1/configuration-anomalies";
        var open = JSON.readTree(assertStatus(200, call("GET", anomalies, null, system, Map.of())).body())
                .path("items").valueStream().filter(row -> "NO_ASSET_ADMIN".equals(row.path("type").asText())
                        && "OPEN".equals(row.path("status").asText())).findFirst().orElseThrow();
        String anomaly = anomalies + "/" + open.path("id").asText();
        Instant grantedAt = Instant.now();
        var grantHeaders = headers(system, 412, otherVersion + 1);
        var restoredGrant = assertStatus(200, call("POST", accounts + "2/roles", role, system, grantHeaders));
        assertEquals(restoredGrant.body(),
                assertStatus(200, call("POST", accounts + "2/roles", role, system, grantHeaders)).body());
        Session restored = login("other");
        assertEquals(beforeApproval, queueEntry(pool, restored, pendingId).orElseThrow());
        assertTrue(Instant.now().isBefore(grantedAt.plusSeconds(300)));
        var resolved = JSON.readTree(assertStatus(200, call("GET", anomaly, null, system, Map.of())).body());
        assertEquals("RESOLVED", resolved.path("status").asText());
        assertEquals(open.path("relatedTodos"), resolved.path("relatedTodos"));
        assertEquals(previousTodos, jdbc.queryForList("""
                SELECT id,business_id,todo_status,opened_at,closed_at,assignee_account_id
                FROM fams_todo WHERE business_type='INBOUND' AND business_id IN (?,?) ORDER BY id
                """, pendingId, executingId));
        assertEquals(previousReminders, jdbc.queryForList("""
                SELECT id,reminder_type,reminder_business_date,created_at FROM fams_business_reminder
                WHERE business_type='INBOUND' AND business_id=? ORDER BY id
                """, pendingId));
        assertEquals(previousLocks, jdbc.queryForList("""
                SELECT id,asset_id,business_id,lock_version,released_at FROM fams_asset_business_lock
                WHERE business_type='INBOUND' AND business_id IN (?,?) ORDER BY id
                """, pendingId, executingId));
        assertEquals(previousOwner, jdbc.queryForMap("""
                SELECT id,processor_account_id,ownership_version FROM fams_inbound_processing_ownership
                WHERE receipt_id=? AND archived_at IS NULL
                """, executingId));
        assertEquals(receiptFacts, jdbc.queryForList("""
                SELECT id,receipt_status,version,admin_decision_due_at FROM fams_inbound_receipt
                WHERE id IN (?,?) ORDER BY id
                """, pendingId, executingId));
    }

    private JsonNode submitForRoleRecovery(Session creator, String assetBody, int serial) throws Exception {
        var asset = JSON.readTree(assertStatus(201, call("POST", "/api/v1/assets", assetBody,
                creator, headers(creator, serial, null))).body());
        var draft = JSON.readTree(assertStatus(201, call("POST", "/api/v1/inbound-receipts", """
                {"businessDate":"2026-09-24","items":[{"asset":{"id":"%s","version":0},
                  "targetWarehouse":{"id":"1","version":0},"targetLocation":{"id":"1","version":0}}]}
                """.formatted(asset.path("id").asText()), creator, headers(creator, serial + 1, null))).body());
        return JSON.readTree(assertStatus(200, call("POST",
                "/api/v1/inbound-receipts/" + draft.path("id").asText() + "/submit", null,
                creator, headers(creator, serial + 2, draft.path("version").asLong()))).body());
    }

    private void exerciseMultiExecution(JsonNode initial, Session creator,
            Session other, Session admin) throws Exception {
        String id = initial.path("id").asText();
        String path = "/api/v1/inbound-receipts/" + id;
        assertStatus(404, call("GET", "/api/v1/inbound-receipts/999999", null,
                creator, Map.of()));
        assertStatus(409, call("PATCH", path, "{\"notes\":\"late\"}",
                creator, headers(creator, 40, 1L)));
        assertStatus(400, call("POST", path + "/decision",
                "{\"decision\":\"REJECTED\"}", admin, headers(admin, 41, 1L)));
        assertStatus(400, call("POST", path + "/decision",
                "{\"decision\":\"UNKNOWN\"}", admin, headers(admin, 42, 1L)));
        assertStatus(409, call("POST", path + "/decision",
                "{\"decision\":\"APPROVED\"}", admin, headers(admin, 43, 0L)));
        assertStatus(409, call("POST", path + "/claim", null, other, headers(other, 44, 1L)));
        assertStatus(400, call("POST", path + "/cancel",
                "{\"reason\":\" \"}", creator, headers(creator, 45, 1L)));
        assertStatus(409, call("POST", path + "/cancel",
                "{\"reason\":\"No\"}", other, headers(other, 46, 1L)));

        JsonNode approved = JSON.readTree(assertStatus(200, call("POST", path + "/decision",
                "{\"decision\":\"APPROVED\"}", admin, headers(admin, 47, 1L))).body());
        assertEquals(2, approved.path("items").size());
        assertStatus(409, call("POST", path + "/cancel",
                "{\"reason\":\"Too late\"}", creator, headers(creator, 48, 2L)));
        assertStatus(409, call("POST", path + "/claim", null, other, headers(other, 49, 1L)));
        JsonNode claimed = JSON.readTree(assertStatus(200, call("POST", path + "/claim",
                null, other, headers(other, 50, 2L))).body());
        assertEquals("other", claimed.path("currentProcessor").path("processor")
                .path("username").asText());
        assertStatus(409, call("POST", path + "/claim", null, creator,
                headers(creator, 51, 3L)));
        JsonNode first = claimed.path("items").get(0);
        JsonNode second = claimed.path("items").get(1);
        String firstPath = path + "/items/" + first.path("id").asText() + "/accept";
        String firstCode = first.path("assetSnapshot").path("assetCode").asText();
        String valid = "{\"assetVersion\":1,\"lockVersion\":0,\"observedAssetCode\":\""
                + firstCode + "\"}";
        assertStatus(409, call("POST", firstPath, valid, creator, headers(creator, 52, 3L)));
        assertStatus(409, call("POST", firstPath,
                valid.replace("\"lockVersion\":0", "\"lockVersion\":99"),
                other, headers(other, 53, 3L)));
        assertStatus(409, call("POST", firstPath,
                valid.replace("\"assetVersion\":1", "\"assetVersion\":0"),
                other, headers(other, 54, 3L)));
        long receiptNumber = Long.parseLong(id);
        jdbc.update("""
                UPDATE fams_inbound_receipt SET warehouse_first_execution_due_at=UTC_TIMESTAMP(3)-INTERVAL 6 DAY
                WHERE id=?
                """, receiptNumber);
        reminders.scan();
        escalations.escalate();
        var firstNotice = jdbc.queryForObject("""
                SELECT MAX(id) FROM fams_business_reminder WHERE business_type='INBOUND' AND business_id=?
                    AND stage='FIRST_EXECUTION' AND reminder_type='OVERDUE'
                """, Long.class, receiptNumber);
        assertTrue(firstNotice != null);
        var beforeNoticePage = JSON.readTree(assertStatus(200, call("GET", "/api/v1/messages?view=EXCEPTION",
                null, other, Map.of())).body());
        assertTrue(beforeNoticePage.path("items").valueStream()
                .anyMatch(message -> firstNotice.toString().equals(message.path("id").asText())
                        && "REMINDER".equals(message.path("kind").asText())));
        JsonNode partly = JSON.readTree(assertStatus(200, call("POST", firstPath,
                valid, other, headers(other, 55, 3L))).body());
        assertEquals("WAREHOUSE_PROCESSING", partly.path("receipt").path("status").asText());
        assertEquals("ACCEPTED", partly.path("item").path("executionStatus").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM fams_asset_business_lock WHERE released_at IS NULL"));
        for (var session : List.of(other, admin)) {
            var page = JSON.readTree(assertStatus(200, call("GET", "/api/v1/messages?view=EXCEPTION",
                    null, session, Map.of())).body());
            assertTrue(page.path("items").valueStream().noneMatch(message -> id.equals(message.path("businessId").asText())
                    && "FIRST_EXECUTION".equals(message.path("objectStage").asText())));
        }
        assertStatus(404, call("POST", "/api/v1/messages/REMINDER/" + firstNotice + "/read",
                null, other, headers(other, 155, null)));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM fams_business_reminder WHERE id=?",
                Integer.class, firstNotice));
        jdbc.update("""
                UPDATE fams_inbound_receipt SET warehouse_first_execution_due_at=UTC_TIMESTAMP(3)-INTERVAL 7 DAY
                WHERE id=?
                """, receiptNumber);
        reminders.scan();
        escalations.escalate();
        assertEquals(0, jdbc.queryForObject("""
                SELECT COUNT(*) FROM fams_business_reminder r JOIN fams_inbound_receipt x
                    ON x.id=r.business_id AND x.warehouse_first_execution_due_at=r.deadline_at
                WHERE r.business_type='INBOUND' AND x.id=? AND r.stage='FIRST_EXECUTION'
                """, Integer.class, receiptNumber));
        assertStatus(409, call("POST", firstPath, valid, other, headers(other, 56, 4L)));
        String secondCode = second.path("assetSnapshot").path("assetCode").asText();
        String secondValid = valid.replace(firstCode, secondCode);
        exerciseReassignment(path, creator, other, admin);
        assertStatus(409, call("POST", path + "/items/" + second.path("id").asText()
                + "/accept", secondValid, other, headers(other, 157, 5L)));
        JsonNode completed = JSON.readTree(assertStatus(200, call("POST", path + "/items/"
                + second.path("id").asText() + "/accept", secondValid,
                creator, headers(creator, 57, 5L))).body());
        assertEquals("COMPLETED", completed.path("receipt").path("status").asText());
        assertEquals(0, count("SELECT COUNT(*) FROM fams_todo WHERE closed_at IS NULL"));
    }

    private void exerciseReassignment(String path, Session creator, Session other,
            Session admin) throws Exception {
        String endpoint = path + "/reassignment";
        assertStatus(403, call("GET", endpoint, null, other, Map.of()));
        JsonNode snapshot = JSON.readTree(assertStatus(200, call("GET", endpoint,
                null, admin, Map.of())).body());
        assertEquals(2, snapshot.path("items").size());
        assertEquals(-1, snapshot.path("items").get(0).path("lockVersion").asInt());
        String body = JSON.writeValueAsString(Map.of("processorAccountId", 1,
                "ownershipVersion", snapshot.path("ownershipVersion").asLong(),
                "reason", "Old processor unavailable", "evidence", "One accepted; remaining asset verified",
                "unsynchronizedResultsChecked", true, "items", snapshot.path("items")));
        assertStatus(403, call("POST", endpoint, body, creator, headers(creator, 140, 4L)));
        assertStatus(400, call("POST", endpoint, body.replace(":true", ":false"), admin, headers(admin, 141, 4L)));
        assertStatus(409, call("POST", endpoint, body, admin, headers(admin, 142, 3L)));
        assertStatus(409, call("POST", endpoint, body.replace("\"processorAccountId\":1", "\"processorAccountId\":4"),
                admin, headers(admin, 143, 4L)));
        assertStatus(409, call("POST", endpoint, body.replace("\"ownershipVersion\":1", "\"ownershipVersion\":99"),
                admin, headers(admin, 144, 4L)));
        assertStatus(409, call("POST", endpoint, body.replace("\"lockVersion\":0", "\"lockVersion\":99"),
                admin, headers(admin, 145, 4L)));
        jdbc.update("UPDATE fams_system_account SET status='DISABLED' WHERE id=1");
        assertStatus(409, call("POST", endpoint, body, admin, headers(admin, 146, 4L)));
        jdbc.update("UPDATE fams_system_account SET status='ENABLED' WHERE id=1");
        String id = path.substring(path.lastIndexOf('/') + 1);
        String before = jdbc.queryForObject("SELECT CAST(JSON_OBJECT('due',warehouse_first_execution_due_at,"
                + "'scope',parameter_version_id) AS CHAR) FROM fams_inbound_receipt WHERE id=" + id, String.class);
        jdbc.execute("CREATE TRIGGER d615_inbound_audit_failure BEFORE INSERT ON fams_audit_event FOR EACH ROW "
                + "BEGIN IF NEW.action='INBOUND_CONTROLLED_REASSIGNMENT' THEN SIGNAL SQLSTATE '45000' "
                + "SET MESSAGE_TEXT='injected audit failure'; END IF; END");
        try { assertStatus(500, call("POST", endpoint, body, admin, headers(admin, 147, 4L))); }
        finally { jdbc.execute("DROP TRIGGER d615_inbound_audit_failure"); }
        assertEquals(2, count("SELECT processor_account_id FROM fams_inbound_processing_ownership WHERE receipt_id=" + id));
        assertEquals(4, count("SELECT version FROM fams_inbound_receipt WHERE id=" + id));
        assertEquals(0, count("SELECT COUNT(*) FROM fams_idempotency_record WHERE operation_id='reassignInboundReceipt'"));
        jdbc.update("UPDATE fams_system_account SET status='DISABLED' WHERE id=2");
        var responses = race("POST", endpoint, body, admin, 147, 4L);
        assertEquals(JSON.readTree(assertStatus(200, responses.get(0)).body()),
                JSON.readTree(assertStatus(200, responses.get(1)).body()));
        jdbc.update("UPDATE fams_system_account SET status='ENABLED' WHERE id=2");
        JsonNode result = JSON.readTree(responses.get(0).body());
        assertEquals("1", result.path("currentProcessor").path("processor").path("id").asText());
        assertEquals(2, result.path("currentProcessor").path("ownershipVersion").asInt());
        assertEquals(1, count("SELECT COUNT(*) FROM fams_audit_event WHERE action='INBOUND_CONTROLLED_REASSIGNMENT'"));
        assertEquals(1, count("SELECT COUNT(*) FROM fams_inbound_acceptance WHERE receipt_item_id IN "
                + "(SELECT id FROM fams_inbound_receipt_item WHERE receipt_id=" + id + ")"));
        assertEquals(1, count("SELECT COUNT(*) FROM fams_asset_business_lock WHERE business_type='INBOUND' "
                + "AND business_id=" + id + " AND released_at IS NULL"));
        assertEquals(1, count("SELECT assignee_account_id FROM fams_todo WHERE business_type='INBOUND' "
                + "AND business_id=" + id + " AND closed_at IS NULL"));
        assertEquals(before, jdbc.queryForObject("SELECT CAST(JSON_OBJECT('due',warehouse_first_execution_due_at,"
                + "'scope',parameter_version_id) AS CHAR) FROM fams_inbound_receipt WHERE id=" + id, String.class));
        assertStatus(409, call("POST", endpoint, body, admin, headers(admin, 148, 4L)));
        assertStatus(409, call("POST", endpoint, body.replace("Old processor", "Changed processor"),
                admin, headers(admin, 147, 4L)));
    }

    private void exerciseDraftValidation(String validBody, JsonNode draftAsset,
            JsonNode completedAsset, Session creator, Session other, Session admin) throws Exception {
        assertStatus(400, call("POST", "/api/v1/inbound-receipts",
                "{\"businessDate\":\"2026-09-24\",\"items\":[]}",
                creator, headers(creator, 60, null)));
        assertStatus(400, call("POST", "/api/v1/inbound-receipts",
                validBody.replace("2026-09-24", "bad-date"),
                creator, headers(creator, 61, null)));
        assertStatus(409, call("POST", "/api/v1/inbound-receipts",
                validBody.replace("\"asset\":{\"id\":\""
                        + draftAsset.path("id").asText() + "\"",
                        "\"asset\":{\"id\":\"99999\""),
                creator, headers(creator, 62, null)));
        assertStatus(409, call("POST", "/api/v1/inbound-receipts", validBody,
                other, headers(other, 63, null)));
        assertStatus(409, call("POST", "/api/v1/inbound-receipts",
                validBody.replace("\"asset\":{\"id\":\""
                        + draftAsset.path("id").asText() + "\"",
                        "\"asset\":{\"id\":\""
                                + completedAsset.path("id").asText() + "\""),
                creator, headers(creator, 64, null)));

        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("INSERT INTO fams_warehouse (id,code,code_normalized,name,status,version,"
                + "created_at,updated_at) VALUES (2,'WH2','WH2','Other','ACTIVE',0,?,?)",
                now, now);
        jdbc.update("INSERT INTO fams_location (id,code,code_normalized,name,location_type,"
                + "warehouse_id,status,version,created_at,updated_at) "
                + "VALUES (2,'BIN2','BIN2','Other bin','BIN',2,'ACTIVE',0,?,?)", now, now);
        String crossWarehouse = validBody.replace("\"targetLocation\":{\"id\":\"1\"",
                "\"targetLocation\":{\"id\":\"2\"");
        assertStatus(409, call("POST", "/api/v1/inbound-receipts", crossWarehouse,
                creator, headers(creator, 65, null)));
        jdbc.update("""
                INSERT INTO fams_location (id,code,code_normalized,name,location_type,warehouse_id,status,version,
                    created_at,updated_at) VALUES (10002,'ROOM10002','ROOM10002','Office','ROOM',NULL,'ACTIVE',0,?,?)
                """, now, now);
        String noWarehouse = validBody.replace("\"targetLocation\":{\"id\":\"1\"",
                "\"targetLocation\":{\"id\":\"10002\"");
        assertEquals("INBOUND_WAREHOUSE_LOCATION_MISMATCH",
                JSON.readTree(assertStatus(409, call("POST", "/api/v1/inbound-receipts", noWarehouse,
                        creator, headers(creator, 170, null))).body()).path("code").asText());
        jdbc.update("UPDATE fams_location SET status='DISABLED' WHERE id=1");
        assertStatus(409, call("POST", "/api/v1/inbound-receipts", validBody,
                creator, headers(creator, 66, null)));
        jdbc.update("UPDATE fams_location SET status='ACTIVE' WHERE id=1");

        JsonNode draft = JSON.readTree(assertStatus(201, call("POST", "/api/v1/inbound-receipts",
                validBody, creator, headers(creator, 67, null))).body());
        String path = "/api/v1/inbound-receipts/" + draft.path("id").asText();
        assertStatus(404, call("GET", path, null, admin, Map.of()));
        assertStatus(400, call("PATCH", path, "{}", creator, headers(creator, 68, 0L)));
        JsonNode replaced = JSON.readTree(assertStatus(200, call("PATCH", path,
                "{\"items\":[{\"asset\":{\"id\":\""
                        + draftAsset.path("id").asText() + "\",\"version\":0},"
                        + "\"targetWarehouse\":{\"id\":\"1\",\"version\":0},"
                        + "\"targetLocation\":{\"id\":\"1\",\"version\":0}}]}",
                creator, headers(creator, 69, 0L))).body());
        assertEquals(1, replaced.path("version").asInt());
        jdbc.update("UPDATE fams_organization SET status='DISABLED' WHERE id=1");
        assertStatus(409, call("POST", path + "/submit", null, creator,
                headers(creator, 70, 1L)));
        assertEquals(0, count("SELECT COUNT(*) FROM fams_asset_business_lock WHERE released_at IS NULL"));
        jdbc.update("UPDATE fams_organization SET status='ACTIVE' WHERE id=1");
        assertStatus(200, call("POST", path + "/cancel",
                "{\"reason\":\"Validation checked\"}", creator, headers(creator, 71, 1L)));
    }

    private void exerciseConcurrentDecision(String assetBody, Session creator,
            Session admin) throws Exception {
        jdbc.update("UPDATE fams_account_role SET role_code='ASSET_ADMIN' WHERE account_id=2");
        jdbc.update("UPDATE fams_system_account SET authorization_version=authorization_version+1 "
                + "WHERE id=2");
        Session secondAdmin = login("other");
        JsonNode asset = JSON.readTree(assertStatus(201, call("POST", "/api/v1/assets",
                assetBody.replace("Desk", "Decision desk"), creator, headers(creator, 110, null))).body());
        String body = """
                {"businessDate":"2026-09-24","items":[{"asset":{"id":"%s","version":0},
                 "targetWarehouse":{"id":"1","version":0},
                 "targetLocation":{"id":"1","version":0}}]}
                """.formatted(asset.path("id").asText());
        JsonNode receipt = JSON.readTree(assertStatus(201, call("POST", "/api/v1/inbound-receipts",
                body, creator, headers(creator, 111, null))).body());
        String receiptId = receipt.path("id").asText();
        String path = "/api/v1/inbound-receipts/" + receiptId;
        assertStatus(200, call("POST", path + "/submit", null, creator, headers(creator, 112, 0L)));
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        CompletableFuture<HttpResponse<String>> approval = CompletableFuture.supplyAsync(
                () -> competingDecision(ready, start, path, admin, 113, "{\"decision\":\"APPROVED\"}"));
        CompletableFuture<HttpResponse<String>> rejection = CompletableFuture.supplyAsync(
                () -> competingDecision(ready, start, path, secondAdmin, 114,
                        "{\"decision\":\"REJECTED\",\"reason\":\"Not required\"}"));
        ready.await();
        start.countDown();
        HttpResponse<String> approved = approval.get();
        HttpResponse<String> rejected = rejection.get();
        assertTrue((approved.statusCode() == 200 && rejected.statusCode() == 409)
                || (approved.statusCode() == 409 && rejected.statusCode() == 200));
        assertEquals(1, count("SELECT COUNT(*) FROM fams_inbound_decision WHERE receipt_id=" + receiptId));
        assertEquals(1, count("SELECT COUNT(*) FROM fams_audit_event WHERE resource_id=" + receiptId
                + " AND action='INBOUND_ADMIN_DECIDED'"));
        assertEquals(1, count("SELECT COUNT(*) FROM fams_idempotency_record "
                + "WHERE operation_id='decideInboundReceipt' AND resource_id=" + receiptId));
        JsonNode current = JSON.readTree(assertStatus(200, call("GET", path, null, admin, Map.of())).body());
        assertEquals(approved.statusCode() == 200 ? "WAITING_WAREHOUSE_CLAIM" : "REJECTED",
                current.path("status").asText());
        assertEquals(approved.statusCode() == 200 ? 1 : 0,
                count("SELECT COUNT(*) FROM fams_asset_business_lock WHERE asset_id="
                        + asset.path("id").asText() + " AND released_at IS NULL"));
    }

    private HttpResponse<String> competingDecision(CountDownLatch ready, CountDownLatch start, String path,
            Session session, int serial, String body) {
        ready.countDown();
        try {
            start.await();
            return call("POST", path + "/decision", body, session, headers(session, serial, 1L));
        } catch (Exception error) { throw new IllegalStateException(error); }
    }

    private void exerciseConcurrentReplay(String assetBody, Session creator) throws Exception {
        JsonNode asset = JSON.readTree(assertStatus(201, call("POST", "/api/v1/assets",
                assetBody.replace("Desk", "Replay desk"), creator, headers(creator, 100, null))).body());
        String body = """
                {"businessDate":"2026-09-24","items":[{"asset":{"id":"%s","version":0},
                 "targetWarehouse":{"id":"1","version":0},
                 "targetLocation":{"id":"1","version":0}}]}
                """.formatted(asset.path("id").asText());
        int before = count("SELECT COUNT(*) FROM fams_inbound_receipt");
        List<HttpResponse<String>> created = race("POST", "/api/v1/inbound-receipts",
                body, creator, 101, null);
        JsonNode first = JSON.readTree(assertStatus(201, created.get(0)).body());
        assertEquals(first, JSON.readTree(assertStatus(201, created.get(1)).body()));
        assertEquals(before + 1, count("SELECT COUNT(*) FROM fams_inbound_receipt"));
        String path = "/api/v1/inbound-receipts/" + first.path("id").asText();
        List<HttpResponse<String>> submitted = race("POST", path + "/submit", null, creator, 102, 0L);
        assertEquals(JSON.readTree(assertStatus(200, submitted.get(0)).body()),
                JSON.readTree(assertStatus(200, submitted.get(1)).body()));
        assertEquals(1, count("SELECT COUNT(*) FROM fams_asset_business_lock WHERE asset_id="
                + asset.path("id").asText() + " AND released_at IS NULL"));
        assertStatus(409, call("POST", "/api/v1/inbound-receipts",
                body.replace("2026-09-24", "2026-09-25"), creator, headers(creator, 101, null)));
    }

    private List<HttpResponse<String>> race(String method, String path, String body,
            Session session, int serial, Long version) throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        java.util.function.Supplier<HttpResponse<String>> request = () -> {
            ready.countDown();
            try {
                start.await();
                return call(method, path, body, session, headers(session, serial, version));
            } catch (Exception error) { throw new IllegalStateException(error); }
        };
        CompletableFuture<HttpResponse<String>> first = CompletableFuture.supplyAsync(request);
        CompletableFuture<HttpResponse<String>> second = CompletableFuture.supplyAsync(request);
        ready.await();
        start.countDown();
        return List.of(first.get(), second.get());
    }

    private void exerciseConcurrentClaim(String assetBody, Session creator,
            Session other, Session admin) throws Exception {
        JsonNode asset = JSON.readTree(assertStatus(201, call("POST", "/api/v1/assets",
                assetBody.replace("Desk", "Scanner"), creator, headers(creator, 80, null))).body());
        String body = """
                {"businessDate":"2026-09-24","items":[{"asset":{"id":"%s","version":0},
                 "targetWarehouse":{"id":"1","version":0},
                 "targetLocation":{"id":"1","version":0}}]}
                """.formatted(asset.path("id").asText());
        JsonNode receipt = JSON.readTree(assertStatus(201, call("POST",
                "/api/v1/inbound-receipts", body, creator,
                headers(creator, 81, null))).body());
        String path = "/api/v1/inbound-receipts/" + receipt.path("id").asText();
        assertStatus(200, call("POST", path + "/submit", null, creator,
                headers(creator, 82, 0L)));
        assertStatus(200, call("POST", path + "/decision",
                "{\"decision\":\"APPROVED\"}", admin, headers(admin, 83, 1L)));
        CompletableFuture<HttpResponse<String>> first = CompletableFuture.supplyAsync(
                () -> concurrentClaim(path, creator, 84));
        CompletableFuture<HttpResponse<String>> second = CompletableFuture.supplyAsync(
                () -> concurrentClaim(path, other, 85));
        HttpResponse<String> firstResponse = first.get();
        HttpResponse<String> secondResponse = second.get();
        int firstStatus = firstResponse.statusCode();
        int secondStatus = secondResponse.statusCode();
        assertTrue((firstStatus == 200 && secondStatus == 409)
                || (firstStatus == 409 && secondStatus == 200),
                "concurrent claim statuses: " + firstStatus + ", " + secondStatus
                        + "; bodies: " + firstResponse.body() + ", " + secondResponse.body());
        assertEquals(1, count("SELECT COUNT(*) FROM fams_inbound_processing_ownership "
                + "WHERE receipt_id=" + receipt.path("id").asText() + " AND archived_at IS NULL"));
    }

    private HttpResponse<String> concurrentClaim(String path, Session session, int serial) {
        try { return call("POST", path + "/claim", null, session,
                headers(session, serial, 2L)); }
        catch (Exception error) { throw new IllegalStateException(error); }
    }

    private int count(String sql) { return jdbc.queryForObject(sql, Integer.class); }

    private void seed() {
        Timestamp now = Timestamp.from(Instant.parse("2026-09-24T01:00:00Z"));
        jdbc.update("INSERT INTO fams_organization (id,code,code_normalized,name,status,version,"
                + "created_at,updated_at) VALUES (1,'ROOT','ROOT','Root','ACTIVE',0,?,?)", now, now);
        jdbc.update("INSERT INTO fams_asset_category (id,code,code_normalized,name,"
                + "extension_template_json,status,version,created_at,updated_at) "
                + "VALUES (1,'DESK','DESK','Desk','[]','ACTIVE',0,?,?)", now, now);
        jdbc.update("INSERT INTO fams_warehouse (id,code,code_normalized,name,status,version,"
                + "created_at,updated_at) VALUES (1,'WH','WH','Warehouse','ACTIVE',0,?,?)", now, now);
        jdbc.update("INSERT INTO fams_location (id,code,code_normalized,name,location_type,"
                + "warehouse_id,status,version,created_at,updated_at) "
                + "VALUES (1,'BIN','BIN','Bin','BIN',1,'ACTIVE',0,?,?)", now, now);
        for (int id = 1; id <= 4; id++) {
            String name = id == 1 ? "creator" : id == 2 ? "other" : id == 3 ? "admin" : "employee";
            jdbc.update("INSERT INTO fams_employee (id,employee_no,employee_no_normalized,name,"
                    + "organization_id,status,version,created_at,updated_at) "
                    + "VALUES (?,?,?,?,1,'ACTIVE',0,?,?)", id, "E" + id, "E" + id, name, now, now);
            jdbc.update("INSERT INTO fams_system_account (id,employee_id,username,username_normalized,"
                    + "password_hash,status,initial_password_required,failed_attempts,auth_epoch,"
                    + "authorization_version,version,created_at,updated_at) "
                    + "VALUES (?,?,?,?,?,'ENABLED',FALSE,0,0,0,0,?,?)", id, id, name,
                    name.toUpperCase(), new BCryptPasswordEncoder(4).encode(PASSWORD), now, now);
            jdbc.update("INSERT INTO fams_account_role (account_id,role_code,granted_at) "
                    + "VALUES (?,?,?)", id, id == 3 ? "ASSET_ADMIN"
                            : id == 4 ? "EMPLOYEE" : "WAREHOUSE_OPERATOR", now);
        }
        jdbc.update("INSERT INTO fams_numbering_rule (code,code_normalized,target,mode,"
                + "fixed_prefix,date_part,sequence_length,status,version,created_at,updated_at) "
                + "VALUES ('ASSET','ASSET','ASSET','ENTERPRISE','FA','NONE',8,'ACTIVE',0,?,?)", now, now);
        jdbc.update("INSERT INTO fams_numbering_rule (code,code_normalized,target,mode,"
                + "fixed_prefix,date_part,sequence_length,status,version,created_at,updated_at) "
                + "VALUES ('INBOUND','INBOUND','INBOUND_RECEIPT','ENTERPRISE','IN','NONE',8,'ACTIVE',0,?,?)",
                now, now);
        String snapshot = """
                {"timezone":"Asia/Shanghai","workWeek":["MONDAY","TUESDAY","WEDNESDAY",
                "THURSDAY","FRIDAY"],"holidays":[],"adjustedWorkdays":[],
                "adminDecisionDeadlineWorkdays":2,"warehouseClaimDeadlineWorkdays":1,
                "warehouseFirstExecutionDeadlineWorkdays":2,
                "handoverAcceptanceDeadlineNaturalDays":3,"notificationEscalationThresholds":{}}
                """;
        jdbc.update("INSERT INTO fams_business_parameter_version (id,version,status,effective_at,"
                + "actor_account_id,actor_username,snapshot_json,created_at) "
                + "VALUES (1,1,'ACTIVE',?,3,'admin',?,?)", now, snapshot, now);
        jdbc.update("UPDATE fams_business_parameter_state SET current_version=1,"
                + "current_version_id=1 WHERE singleton_id=1");
    }

    private Session login(String name) throws Exception {
        HttpResponse<String> response = assertStatus(200, call("POST", "/api/v1/auth/login",
                "{\"username\":\"" + name + "\",\"password\":\"" + PASSWORD + "\"}",
                null, Map.of("Content-Type", "application/json")));
        return new Session(response.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0],
                JSON.readTree(response.body()).path("csrfToken").asText());
    }

    private Map<String, String> headers(Session session, int serial, Long version) {
        Map<String, String> result = new HashMap<>(Map.of("Content-Type", "application/json",
                "X-CSRF-Token", session.csrf(), "Idempotency-Key",
                "a0000000-0000-4000-8000-%012d".formatted(serial)));
        if (version != null) { result.put("If-Match-Version", version.toString()); }
        return result;
    }

    private HttpResponse<String> call(String method, String path, String body,
            Session session, Map<String, String> headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        headers.forEach(builder::header);
        if (session != null) { builder.header("Cookie", session.cookie()); }
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body));
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> assertStatus(int expected, HttpResponse<String> result) {
        assertEquals(expected, result.statusCode(), result.body());
        return result;
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) { throw new IllegalStateException(name + " is required"); }
        return value;
    }

    private record Session(String cookie, String csrf) { }

    @SpringBootApplication(scanBasePackages = "com.fams")
    static class TestApplication {
        public static void main(String[] args) { SpringApplication.run(TestApplication.class, args); }
    }
}
