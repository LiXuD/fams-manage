package com.fams.assetimport;

import com.fams.business.InitialRepairPort;
import com.fams.business.InitialScrapPort;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Deterministic preview: reference snapshots and existing identities are supplied by the application transaction. */
public final class AssetImportPreflight {
    /**
     * Generic master-data reference row; {@code scopeId} carries the parent constraint (the
     * warehouse of a location, the organization of an employee) or null when unscoped.
     */
    public record Reference(long id, String code, String name, String status, Long scopeId) { }
    /** Immutable preflight input: every reference list plus the already-used identities. */
    public record Catalog(List<Reference> categories, List<Reference> organizations,
                          List<Reference> warehouses, List<Reference> locations,
                          List<Reference> employees, Set<String> existingAssetCodes,
                          Set<String> existingSerialNumbers) {
        /** Defensively copies all lists and sets so a snapshot cannot be mutated afterwards. */
        public Catalog {
            categories = List.copyOf(categories);
            organizations = List.copyOf(organizations);
            warehouses = List.copyOf(warehouses);
            locations = List.copyOf(locations);
            employees = List.copyOf(employees);
            existingAssetCodes = Set.copyOf(existingAssetCodes);
            existingSerialNumbers = Set.copyOf(existingSerialNumbers);
        }
    }
    /**
     * Fully resolved row that passed every check: validated literals, resolved reference ids and
     * the embedded repair, loss and factory-disposition facts needed to publish the opening
     * state.
     */
    public record ReadyRow(int sheetRow, String assetCode, String name, long categoryId,
                           long organizationId, String model, String unit, String serialNumber,
                           String state, Long warehouseId, Long locationId, Long usingOrganizationId,
                           Long employeeId, java.time.LocalDate borrowedDate,
                           java.time.LocalDate expectedReturnDate, String preScrapState,
                           String scrapReason, String scrapCondition, String proposedDisposition,
                           String preRepairState, InitialRepairPort.Facts repairFacts,
                           InitialScrapPort.LossFacts lossFacts,
                           InitialScrapPort.FactoryDisposition factoryDisposition) { }
    /** Outcome of one preflight run: publishable rows plus every cell error, parse errors included. */
    public record Result(List<ReadyRow> ready, List<AssetImportWorkbook.CellError> errors) {
        /** Defensively copies both lists so a published result cannot be mutated afterwards. */
        public Result {
            ready = List.copyOf(ready);
            errors = List.copyOf(errors);
        }
    }

    private static final Map<String, String> DEFAULT_COLUMNS = Map.ofEntries(
            Map.entry("assetCode", "资产编码"), Map.entry("name", "名称"),
            Map.entry("category", "分类编码"), Map.entry("organization", "所属组织编码"),
            Map.entry("model", "型号"), Map.entry("unit", "单位"),
            Map.entry("serialNumber", "序列号"), Map.entry("state", "资产状态"),
            Map.entry("warehouse", "仓库编码"), Map.entry("location", "位置编码"),
            Map.entry("usingOrganization", "使用组织编码"), Map.entry("employee", "使用人编号"),
            Map.entry("borrowedDate", "借出日期"), Map.entry("expectedReturnDate", "预计归还日"),
            Map.entry("preScrapState", "报废前状态"), Map.entry("scrapReason", "报废原因"),
            Map.entry("scrapCondition", "报废前现状"), Map.entry("proposedDisposition", "建议处置方式"),
            Map.entry("preRepairState", "维修前状态"), Map.entry("repairStage", "当前维修阶段"),
            Map.entry("repairFault", "维修故障"), Map.entry("repairImpact", "影响程度"),
            Map.entry("repairOccurredAt", "故障发生时刻"), Map.entry("repairAcceptedAt", "接修时刻"),
            Map.entry("repairLocation", "接修位置编码"), Map.entry("repairEvidence", "维修承接依据"),
            Map.entry("factoryProvider", "厂家名称"), Map.entry("factoryContact", "厂家联系人"),
            Map.entry("factoryPhone", "厂家联系电话"), Map.entry("factoryDestination", "厂家实物去向"),
            Map.entry("factoryDispatchedAt", "实际寄出时刻"), Map.entry("factoryDispatchEvidence", "寄出依据"),
            Map.entry("factoryDue", "预计收回日期"), Map.entry("factoryCostPolicy", "返厂费用规则"),
            Map.entry("factoryCostLimit", "返厂费用限额"), Map.entry("factoryRoundNumber", "当前返厂轮次"),
            Map.entry("lossLastSeenAt", "最后见到时刻"), Map.entry("lossLastLocation", "最后见到地点"),
            Map.entry("lossConfirmedAt", "确认遗失时刻"), Map.entry("lossEvidence", "遗失责任依据"),
            Map.entry("factoryDispositionAt", "厂家实际处置时刻"), Map.entry("factoryDispositionEvidence", "厂家处置凭证"));

    private AssetImportPreflight() { }

    /**
     * Builds the effective field-to-column mapping: default template headers apply for every
     * canonical field whose default column exists in the sheet, then the caller's selections
     * override them.
     *
     * @param parsed workbook parse result supplying the actual sheet headers
     * @param selectedColumns caller-chosen overrides keyed by canonical field name
     * @return immutable field-to-column mapping
     * @throws IllegalArgumentException with code {@code ASSET_IMPORT_MAPPING_INVALID} for unknown
     *         field keys, mappings to columns absent from the sheet or duplicate column targets
     */
    public static Map<String, String> columns(AssetImportWorkbook.Parsed parsed,
            Map<String, String> selectedColumns) {
        if (parsed == null || selectedColumns == null
                || !DEFAULT_COLUMNS.keySet().containsAll(selectedColumns.keySet())) {
            throw new IllegalArgumentException("ASSET_IMPORT_MAPPING_INVALID");
        }
        Map<String, String> mapping = new HashMap<>();
        DEFAULT_COLUMNS.forEach((field, column) -> {
            if (parsed.columns().contains(column)) { mapping.put(field, column); }
        });
        mapping.putAll(selectedColumns);
        if (mapping.values().stream().anyMatch(value -> value == null || !parsed.columns().contains(value))
                || new HashSet<>(mapping.values()).size() != mapping.size()) {
            throw new IllegalArgumentException("ASSET_IMPORT_MAPPING_INVALID");
        }
        return Map.copyOf(mapping);
    }

    /**
     * Deterministically validates every populated row against the supplied catalog snapshot:
     * required fields and length limits, reference resolution by code or unique active name
     * (respecting the parent scope), duplicate and already-existing asset codes and serial
     * numbers, and the custody-state specific rules for stock, in-use, borrowed, pending-scrap
     * (including loss write-off and factory disposition timestamps) and repair or factory-repair
     * openings. A row becomes ready only when it produced no error at all.
     *
     * @param parsed workbook parse result
     * @param selectedColumns caller-chosen mapping overrides
     * @param catalog snapshot of references and existing identities for this run
     * @param now validation instant; future-dated timestamps are rejected against it
     * @return ready rows and the full ordered error list
     * @throws IllegalArgumentException with code {@code ASSET_IMPORT_CATALOG_MISSING} when no
     *         catalog snapshot was supplied, or {@code ASSET_IMPORT_MAPPING_INVALID} via
     *         {@link #columns} for a broken mapping
     */
    public static Result check(AssetImportWorkbook.Parsed parsed, Map<String, String> selectedColumns,
            Catalog catalog, Instant now) {
        return check(parsed, selectedColumns, catalog, now, AssetImportMode.INITIAL);
    }

    static Result check(AssetImportWorkbook.Parsed parsed, Map<String, String> selectedColumns,
            Catalog catalog, Instant now, AssetImportMode mode) {
        if (catalog == null) { throw new IllegalArgumentException("ASSET_IMPORT_CATALOG_MISSING"); }
        Map<String, String> mapping = columns(parsed, selectedColumns);
        List<ReadyRow> ready = new ArrayList<>();
        List<AssetImportWorkbook.CellError> errors = new ArrayList<>(parsed.errors());
        Set<Integer> invalidRows = new HashSet<>();
        for (var error : parsed.errors()) { invalidRows.add(error.sheetRow()); }
        var references = new References(catalog);
        Set<String> codes = normalizedSet(catalog.existingAssetCodes());
        Set<String> serials = normalizedSet(catalog.existingSerialNumbers());
        for (var row : parsed.rows()) {
            int before = errors.size();
            String code = value(row, mapping, "assetCode");
            String serial = value(row, mapping, "serialNumber");
            String name = required(row, mapping, "name", errors);
            String model = required(row, mapping, "model", errors);
            String unit = required(row, mapping, "unit", errors);
            limit(row, mapping, "assetCode", code, 128, errors);
            limit(row, mapping, "name", name, 256, errors);
            limit(row, mapping, "model", model, 128, errors);
            limit(row, mapping, "unit", unit, 32, errors);
            limit(row, mapping, "serialNumber", serial, 128, errors);
            Long category = reference(row, mapping, "category", references.categories(), null, errors);
            Long organization = reference(row, mapping, "organization", references.organizations(), null, errors);
            String state = mode == AssetImportMode.DAILY
                    ? value(row, mapping, "state") : required(row, mapping, "state", errors);
            // Invalid rows also reserve their identities for duplicate reporting on subsequent rows.
            if (!code.isBlank() && !codes.add(normalize(code))) {
                errors.add(error(row, mapping, "assetCode", code, "DUPLICATE_ASSET_CODE"));
            }
            if (!serial.isBlank() && !serials.add(normalize(serial))) {
                errors.add(error(row, mapping, "serialNumber", serial, "DUPLICATE_SERIAL_NUMBER"));
            }
            Opening opening = mode == AssetImportMode.DAILY
                    ? dailyOpening(row, mapping, state, errors)
                    : initialOpening(row, mapping, state, references, now, errors);
            var placement = placement(row, mapping, references, opening, mode, errors);
            if (errors.size() == before && !invalidRows.contains(row.sheetRow())) {
                ready.add(new ReadyRow(row.sheetRow(), code, name, category, organization, model, unit,
                        serial, opening.state(), placement.warehouse(), placement.location(),
                        placement.usingOrganization(), placement.employee(), placement.borrowedDate(),
                        placement.expectedReturnDate(), opening.preScrapState(), opening.scrapReason(),
                        opening.scrapCondition(), opening.proposedDisposition(), opening.preRepairState(),
                        opening.repair(), opening.loss(), opening.factoryDisposition()));
            }
        }
        return new Result(List.copyOf(ready), List.copyOf(errors));
    }

    private static Set<String> normalizedSet(Set<String> values) {
        Set<String> normalized = new HashSet<>();
        for (String value : values) {
            normalized.add(normalize(value));
        }
        return normalized;
    }

    private record Opening(String state, String custodyState, String preScrapState, String scrapReason,
            String scrapCondition, String proposedDisposition, String preRepairState, InitialRepairPort.Facts repair,
            InitialScrapPort.LossFacts loss, InitialScrapPort.FactoryDisposition factoryDisposition) { }

    private static final Opening DAILY_OPENING = new Opening("待入库", "待入库",
            null, null, null, null, null, null, null, null);

    private static Opening dailyOpening(AssetImportWorkbook.DataRow row, Map<String, String> mapping,
            String state, List<AssetImportWorkbook.CellError> errors) {
        if (!state.isBlank() && !"待入库".equals(state)) {
            errors.add(error(row, mapping, "state", state, "UNSUPPORTED_DAILY_STATE"));
        }
        return DAILY_OPENING;
    }

    private static Opening initialOpening(AssetImportWorkbook.DataRow row, Map<String, String> mapping,
            String state, References catalog, Instant now, List<AssetImportWorkbook.CellError> errors) {
        String preScrapState = null;
        String scrapReason = null;
        String scrapCondition = null;
        String proposedDisposition = null;
        String custodyState = state;
        String preRepairState = null;
        InitialRepairPort.Facts repair = null;
        InitialScrapPort.LossFacts loss = null;
        InitialScrapPort.FactoryDisposition factoryDisposition = null;
        boolean pendingScrap = "待报废".equals(state);
        if (pendingScrap) {
            preScrapState = required(row, mapping, "preScrapState", errors);
            custodyState = preScrapState;
        }
        boolean factoryOpening = "返厂维修".equals(custodyState);
        boolean repairOpening = "维修中".equals(custodyState) || factoryOpening;
        if (repairOpening) {
            preRepairState = required(row, mapping, "preRepairState", errors);
            custodyState = preRepairState;
            if (!List.of("在库", "在用个人", "在用公用", "借出").contains(preRepairState)) {
                if (!preRepairState.isBlank()) {
                    errors.add(error(row, mapping, "preRepairState", preRepairState,
                            "UNSUPPORTED_PRE_REPAIR_STATE"));
                }
                custodyState = null;
            }
            repair = repairFacts(row, mapping, catalog, factoryOpening, now, errors);
        }
        if (pendingScrap) {
            proposedDisposition = required(row, mapping, "proposedDisposition", errors);
            var disposition = scrapDisposition(row, mapping, preScrapState, proposedDisposition, repair, now, errors);
            loss = disposition.loss();
            factoryDisposition = disposition.factory();
            if (!disposition.supported()) {
                custodyState = null;
            }
            scrapReason = required(row, mapping, "scrapReason", errors);
            scrapCondition = required(row, mapping, "scrapCondition", errors);
            limit(row, mapping, "scrapReason", scrapReason, 2000, errors);
            limit(row, mapping, "scrapCondition", scrapCondition, 2000, errors);
            limit(row, mapping, "proposedDisposition", proposedDisposition, 500, errors);
        }
        return new Opening(state, custodyState, preScrapState, scrapReason, scrapCondition,
                proposedDisposition, preRepairState, repair, loss, factoryDisposition);
    }

    private record ScrapDisposition(boolean supported, InitialScrapPort.LossFacts loss,
            InitialScrapPort.FactoryDisposition factory) { }

    private static ScrapDisposition scrapDisposition(AssetImportWorkbook.DataRow row, Map<String, String> mapping,
            String original, String proposed, InitialRepairPort.Facts repair, Instant now,
            List<AssetImportWorkbook.CellError> errors) {
        boolean factory = "返厂维修".equals(original);
        boolean writeOff = List.of("遗失核销", "LOSS_WRITTEN_OFF").contains(proposed);
        boolean normalCustody = List.of("在库", "在用个人", "在用公用").contains(original);
        if (writeOff && (factory || normalCustody || "借出".equals(original))) {
            var loss = lossFacts(row, mapping, now, errors);
            if (factory) {
                validateLastSeen(row, mapping, loss.lastSeenAt(), repair.factory().dispatchedAt(), errors);
            }
            return new ScrapDisposition(true, loss, null);
        }
        if (factory && List.of("FACTORY_RETAINED", "FACTORY_DESTROYED").contains(proposed)) {
            var fact = factoryDisposition(row, mapping, proposed, repair.factory().dispatchedAt(), now, errors);
            return new ScrapDisposition(true, null, fact);
        }
        if (writeOff || factory || repair == null && !normalCustody) {
            if (!original.isBlank()) {
                errors.add(error(row, mapping, "preScrapState", original, "UNSUPPORTED_PRE_SCRAP_STATE"));
            }
            return new ScrapDisposition(false, null, null);
        }
        return new ScrapDisposition(true, null, null);
    }

    private static void validateLastSeen(AssetImportWorkbook.DataRow row, Map<String, String> mapping,
            Instant lastSeen, Instant dispatched, List<AssetImportWorkbook.CellError> errors) {
        if (lastSeen != null && dispatched != null && lastSeen.isBefore(dispatched)) {
            errors.add(error(row, mapping, "lossLastSeenAt", lastSeen.toString(), "INITIAL_LOSS_TIME_INVALID"));
        }
    }

    private static InitialScrapPort.FactoryDisposition factoryDisposition(AssetImportWorkbook.DataRow row,
            Map<String, String> mapping, String proposed, Instant dispatched, Instant now,
            List<AssetImportWorkbook.CellError> errors) {
        Instant occurred = instant(row, mapping, "factoryDispositionAt", errors);
        if (occurred != null && (occurred.isAfter(now) || dispatched != null && occurred.isBefore(dispatched))) {
            errors.add(error(row, mapping, "factoryDispositionAt", occurred.toString(),
                    "INITIAL_FACTORY_DISPOSITION_TIME_INVALID"));
        }
        return new InitialScrapPort.FactoryDisposition(proposed, occurred,
                repairText(row, mapping, "factoryDispositionEvidence", 2000, errors));
    }

    private record Placement(Long warehouse, Long location, Long usingOrganization, Long employee,
            LocalDate borrowedDate, LocalDate expectedReturnDate) { }

    private static Placement placement(AssetImportWorkbook.DataRow row, Map<String, String> mapping,
            References catalog, Opening opening, AssetImportMode mode, List<AssetImportWorkbook.CellError> errors) {
        Long warehouse = null;
        Long location = null;
        Long usingOrganization = null;
        Long employee = null;
        LocalDate borrowedDate = null;
        LocalDate expectedReturnDate = null;
        String custodyState = opening.custodyState();
        String state = opening.state();
        if ("在库".equals(custodyState) || mode == AssetImportMode.DAILY) {
            warehouse = reference(row, mapping, "warehouse", catalog.warehouses(), null, errors);
            location = reference(row, mapping, "location", catalog.locations(), warehouse, errors);
        } else if ("在用个人".equals(custodyState) || "在用公用".equals(custodyState) || "借出".equals(custodyState)) {
            usingOrganization = reference(row, mapping, "usingOrganization",
                    catalog.organizations(), null, errors);
            employee = reference(row, mapping, "employee", catalog.employees(), usingOrganization, errors);
            location = reference(row, mapping, "location", catalog.locations(), null, errors);
            if ("借出".equals(custodyState)) {
                borrowedDate = date(row, mapping, "borrowedDate", errors);
                expectedReturnDate = date(row, mapping, "expectedReturnDate", errors);
                if (borrowedDate != null && expectedReturnDate != null
                        && !expectedReturnDate.isAfter(borrowedDate)) {
                    errors.add(error(row, mapping, "expectedReturnDate",
                            expectedReturnDate.toString(), "BORROW_DATE_ORDER_INVALID"));
                }
            }
        } else if (!state.isBlank() && !"待报废".equals(state) && opening.repair() == null) {
            errors.add(error(row, mapping, "state", state, "UNSUPPORTED_INITIAL_STATE"));
        }
        return new Placement(warehouse, location, usingOrganization, employee, borrowedDate, expectedReturnDate);
    }

    private static InitialScrapPort.LossFacts lossFacts(AssetImportWorkbook.DataRow row,
            Map<String, String> mapping, Instant now, List<AssetImportWorkbook.CellError> errors) {
        Instant lastSeen = instant(row, mapping, "lossLastSeenAt", errors);
        Instant confirmed = instant(row, mapping, "lossConfirmedAt", errors);
        if (confirmed != null && (confirmed.isAfter(now) || lastSeen != null && lastSeen.isAfter(confirmed))) {
            errors.add(error(row, mapping, "lossConfirmedAt", confirmed.toString(), "INITIAL_LOSS_TIME_INVALID"));
        }
        return new InitialScrapPort.LossFacts(lastSeen, repairText(row, mapping, "lossLastLocation", 500, errors),
                confirmed, repairText(row, mapping, "lossEvidence", 2000, errors));
    }

    private static InitialRepairPort.Facts repairFacts(AssetImportWorkbook.DataRow row, Map<String, String> mapping,
            References catalog, boolean factory, Instant now, List<AssetImportWorkbook.CellError> errors) {
        String stage = required(row, mapping, "repairStage", errors);
        if (!stage.isBlank() && !(factory ? "已寄出".equals(stage) : List.of("原地维修", "移出接修").contains(stage))) {
            errors.add(error(row, mapping, "repairStage", stage, "UNSUPPORTED_INITIAL_REPAIR_STAGE"));
        }
        String fault = repairText(row, mapping, "repairFault", 2000, errors);
        String impact = required(row, mapping, "repairImpact", errors);
        if (!impact.isBlank() && !List.of("LOW", "MEDIUM", "HIGH").contains(impact)) {
            errors.add(error(row, mapping, "repairImpact", impact, "INVALID_REPAIR_IMPACT"));
        }
        Instant occurred = instant(row, mapping, "repairOccurredAt", errors);
        Instant accepted = instant(row, mapping, "repairAcceptedAt", errors);
        if (occurred != null && accepted != null && accepted.isBefore(occurred)) {
            errors.add(error(row, mapping, "repairAcceptedAt", accepted.toString(),
                    "INITIAL_REPAIR_TIME_ORDER_INVALID"));
        }
        if (accepted != null && accepted.isAfter(now)) {
            errors.add(error(row, mapping, "repairAcceptedAt", accepted.toString(), "INITIAL_REPAIR_TIME_IN_FUTURE"));
        }
        String evidence = repairText(row, mapping, "repairEvidence", 2000, errors);
        Long place = "移出接修".equals(stage) || factory && !value(row, mapping, "repairLocation").isBlank()
                ? reference(row, mapping, "repairLocation", catalog.locations(), null, errors) : null;
        return new InitialRepairPort.Facts(stage, fault, impact, occurred, accepted, place, evidence,
                factory ? factoryFacts(row, mapping, accepted, now, errors) : null);
    }

    private static InitialRepairPort.Factory factoryFacts(AssetImportWorkbook.DataRow row, Map<String, String> mapping,
            Instant accepted, Instant now, List<AssetImportWorkbook.CellError> errors) {
        String number = required(row, mapping, "factoryRoundNumber", errors);
        int round = 0;
        if (number.matches("[1-9][0-9]{0,8}")) {
            round = Integer.parseInt(number);
        } else if (!number.isBlank()) {
            errors.add(error(row, mapping, "factoryRoundNumber", number, "INVALID_INITIAL_FACTORY_ROUND"));
        }
        String provider = repairText(row, mapping, "factoryProvider", 200, errors);
        String contact = repairText(row, mapping, "factoryContact", 100, errors);
        String phone = repairText(row, mapping, "factoryPhone", 64, errors);
        String destination = repairText(row, mapping, "factoryDestination", 500, errors);
        Instant dispatch = instant(row, mapping, "factoryDispatchedAt", errors);
        if (accepted != null && dispatch != null && dispatch.isBefore(accepted)) {
            errors.add(error(row, mapping, "factoryDispatchedAt", dispatch.toString(),
                    "INITIAL_REPAIR_TIME_ORDER_INVALID"));
        }
        if (dispatch != null && dispatch.isAfter(now)) {
            errors.add(error(row, mapping, "factoryDispatchedAt", dispatch.toString(),
                    "INITIAL_REPAIR_TIME_IN_FUTURE"));
        }
        var due = date(row, mapping, "factoryDue", errors);
        String evidence = repairText(row, mapping, "factoryDispatchEvidence", 2000, errors);
        String policy = required(row, mapping, "factoryCostPolicy", errors);
        var limit = factoryCostLimit(row, mapping, policy, errors);
        return new InitialRepairPort.Factory(round, provider, contact, phone, destination, dispatch, evidence, due,
                policy, limit);
    }

    private static BigDecimal factoryCostLimit(AssetImportWorkbook.DataRow row, Map<String, String> mapping,
            String policy, List<AssetImportWorkbook.CellError> errors) {
        String amount = value(row, mapping, "factoryCostLimit");
        BigDecimal limit = null;
        if ("LIMITED".equals(policy) && amount.matches("[0-9]{1,12}([.][0-9]{1,2})?")) {
            limit = new BigDecimal(amount);
        }
        if ("NO_COST".equals(policy) && amount.isBlank()) {
            limit = BigDecimal.ZERO;
        } else if (!policy.isBlank()
                && !(("UNLIMITED".equals(policy) && amount.isBlank()) || limit != null && limit.signum() > 0)) {
            errors.add(error(row, mapping, "factoryCostPolicy", policy, "INVALID_INITIAL_FACTORY_COST_POLICY"));
        }
        return limit;
    }

    private static String repairText(AssetImportWorkbook.DataRow row, Map<String, String> mapping,
            String field, int maximum, List<AssetImportWorkbook.CellError> errors) {
        String result = required(row, mapping, field, errors);
        limit(row, mapping, field, result, maximum, errors);
        return result;
    }

    private static Instant instant(AssetImportWorkbook.DataRow row, Map<String, String> mapping,
            String field, List<AssetImportWorkbook.CellError> errors) {
        String raw = required(row, mapping, field, errors);
        if (raw.isBlank()) {
            return null;
        }
        try {
            Instant value = Instant.parse(raw);
            if (value.equals(value.truncatedTo(ChronoUnit.MILLIS))) {
                return value;
            }
        } catch (DateTimeParseException invalid) {
            errors.add(error(row, mapping, field, raw, "INVALID_INITIAL_REPAIR_TIMESTAMP"));
            return null;
        }
        errors.add(error(row, mapping, field, raw, "INVALID_INITIAL_REPAIR_TIMESTAMP"));
        return null;
    }

    private record References(ReferenceIndex categories, ReferenceIndex organizations, ReferenceIndex warehouses,
            ReferenceIndex locations, ReferenceIndex employees) {
        References(Catalog catalog) {
            this(new ReferenceIndex(catalog.categories()), new ReferenceIndex(catalog.organizations()),
                    new ReferenceIndex(catalog.warehouses()), new ReferenceIndex(catalog.locations()),
                    new ReferenceIndex(catalog.employees()));
        }
    }

    /** Codes win even when inactive. Name fallback counts only active rows in the requested scope. */
    private static final class ReferenceIndex {
        private final Map<String, Reference> byCode = new HashMap<>();
        private final Map<ScopedName, List<Reference>> activeNames = new HashMap<>();

        ReferenceIndex(List<Reference> references) {
            for (Reference reference : references) {
                byCode.putIfAbsent(normalize(reference.code()), reference);
                if ("ACTIVE".equals(reference.status())) {
                    addName(reference, null);
                    if (reference.scopeId() != null) {
                        addName(reference, reference.scopeId());
                    }
                }
            }
        }

        private void addName(Reference reference, Long scope) {
            var key = new ScopedName(reference.name(), scope);
            activeNames.computeIfAbsent(key, ignored -> new ArrayList<>()).add(reference);
        }

        private record ScopedName(String name, Long scope) { }
    }

    private static Long reference(AssetImportWorkbook.DataRow row, Map<String, String> mapping,
            String field, ReferenceIndex references, Long scope, List<AssetImportWorkbook.CellError> errors) {
        String input = required(row, mapping, field, errors);
        if (input.isBlank()) {
            return null;
        }
        Reference match = references.byCode.get(normalize(input));
        if (match != null) {
            if (!"ACTIVE".equals(match.status()) || (scope != null && !scope.equals(match.scopeId()))) {
                errors.add(error(row, mapping, field, input, "REFERENCE_INACTIVE_OR_OUT_OF_SCOPE"));
                return null;
            }
            return match.id();
        }
        var name = new ReferenceIndex.ScopedName(input, scope);
        List<Reference> byName = references.activeNames.getOrDefault(name, List.of());
        if (byName.size() != 1) {
            errors.add(error(row, mapping, field, input,
                    byName.isEmpty() ? "REFERENCE_NOT_FOUND" : "REFERENCE_NAME_AMBIGUOUS"));
            return null;
        }
        return byName.getFirst().id();
    }

    private static java.time.LocalDate date(AssetImportWorkbook.DataRow row,
            Map<String, String> mapping, String field, List<AssetImportWorkbook.CellError> errors) {
        String text = required(row, mapping, field, errors);
        if (text.isEmpty()) { return null; }
        try {
            return java.time.LocalDate.parse(text);
        } catch (DateTimeParseException invalid) {
            errors.add(error(row, mapping, field, text, "DATE_INVALID"));
            return null;
        }
    }

    private static String required(AssetImportWorkbook.DataRow row, Map<String, String> mapping,
            String field, List<AssetImportWorkbook.CellError> errors) {
        String result = value(row, mapping, field);
        if (result.isBlank()) { errors.add(error(row, mapping, field, result, "REQUIRED")); }
        return result;
    }

    private static void limit(AssetImportWorkbook.DataRow row, Map<String, String> mapping,
            String field, String value, int maximum, List<AssetImportWorkbook.CellError> errors) {
        if (value.length() > maximum) {
            errors.add(error(row, mapping, field, value, "FIELD_TOO_LONG"));
        }
    }

    private static String value(AssetImportWorkbook.DataRow row, Map<String, String> mapping, String field) {
        String column = mapping.get(field);
        return column == null ? "" : row.values().get(column).strip();
    }

    private static String normalize(String value) {
        return value.strip().toUpperCase(Locale.ROOT);
    }

    private static AssetImportWorkbook.CellError error(AssetImportWorkbook.DataRow row,
            Map<String, String> mapping, String field, String original, String reason) {
        return new AssetImportWorkbook.CellError(row.sheetRow(),
                mapping.getOrDefault(field, DEFAULT_COLUMNS.get(field)), original, reason);
    }
}
