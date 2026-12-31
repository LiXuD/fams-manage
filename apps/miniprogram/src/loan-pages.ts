import type { MiniServices } from "./pages.ts";
import { MiniRequestError } from "./session.ts";
import { subscribeReminder, subscriptionTemplate, subscriptionUpdate, type SubscriptionScene } from "./subscription.ts";
import type { AssetReturn, BusinessPage, Loan, ReturnAssetChoice } from "../../../packages/api-types/src/loan";

interface Data {
    busy: boolean; error: string; notice: string; retryable: boolean; loans: Loan[]; returns: AssetReturn[];
    returnProgress: (AssetReturn & { canRetryLoss?: boolean }) | null; selected: Loan | null; assets: ReturnAssetChoice[]; selectedAsset: ReturnAssetChoice | null;
    reason: string; dueDate: string; page: number; total: number; subscriptionTemplate: string; subscriptionNotice: string;
    missingDate?: string; missingTime?: string; missingLocation?: string; missingCircumstances?: string;
    focusedReturn: boolean; scrapEligible: boolean; scrapNotice: string;
}
interface Context { data: Data; setData(data: Partial<Data>): void }
interface Input { detail: { value: string } }
interface Selection { currentTarget: { dataset: { id: string } } }
function message(error: unknown) {
    if (error instanceof MiniRequestError) {
        if (error.status === 401) return "登录已失效，请重新登录。";
        if (error.status === 403 || error.status === 404) return "没有当前记录或操作的权限。";
        if (error.status === 409) return "责任、日期或处理状态已变更，请刷新核对。";
        if (error.status === 400) return "请核对归还日期和操作原因。";
    }
    return "操作结果尚未确认，请重试上次操作或刷新查询。";
}

/** M05 native handlers retain the original key, version and payload after an uncertain response. */
export function createLoanPage(getServices: () => MiniServices) {
    let live = false; let generation = 0; let identity = ""; let services: MiniServices | null = null;
    let focusAssetId = "";
    const owner = (active: MiniServices) => JSON.stringify([active.sessions.identity, active.sessions.identityRevision]);
    let pending: { path: string; key: string; version: number; body: unknown } | null = null;
    const loadScrapEligibility = async (page: Context, asset: ReturnAssetChoice | null, current: number) => {
        const active = services;
        if (!active || asset?.lifecycleStatus !== "IN_USE" || !/^[1-9][0-9]{0,18}$/.test(asset.id)) return;
        const stillSelected = () => live && generation === current && owner(active) === identity
            && page.data.selectedAsset?.id === asset.id;
        try {
            const eligible = await active.sessions.request("GET",
                `/api/v1/mini/scrap-requests/eligible?page=1&pageSize=20&assetId=${asset.id}`) as BusinessPage<ReturnAssetChoice>;
            if (stillSelected()) page.setData({ scrapEligible: eligible.items.some(row => row.id === asset.id) });
        } catch {
            if (stillSelected()) page.setData({ scrapNotice: "暂时无法核对报废资格，请刷新后重试。" });
        }
    };
    const load = async (page: Context, current: number) => {
        page.setData({ scrapEligible: false, scrapNotice: "" });
        const focus = focusAssetId ? `&assetId=${encodeURIComponent(focusAssetId)}` : "";
        const [loans, returns, assets] = await Promise.all([
            services!.sessions.request("GET", `/api/v1/mini/loans?page=${page.data.page}&pageSize=20`) as Promise<BusinessPage<Loan>>,
            services!.sessions.request("GET", `/api/v1/mini/asset-returns?page=${page.data.page}&pageSize=20`) as Promise<BusinessPage<AssetReturn>>,
            services!.sessions.request("GET", `/api/v1/mini/asset-returns/eligible-assets?page=${focus ? 1 : page.data.page}&pageSize=20${focus}`) as Promise<BusinessPage<ReturnAssetChoice>>]);
        if (!live || generation !== current || !services || identity !== owner(services)) return;
        const selectedAsset = focus && !page.data.selected
            ? assets.items.find(asset => asset.id === focusAssetId) ?? null : page.data.selectedAsset;
        page.setData({
            loans: loans.items, returns: returns.items, assets: assets.items,
            focusedReturn: !!focus, selectedAsset,
            total: Math.max(loans.total, returns.total, assets.total) });
        await loadScrapEligibility(page, selectedAsset, current);
    };
    const mutate = async (page: Context, path: string, version: number, body: unknown) => {
        if (!services || !live || page.data.busy || identity !== owner(services)) return;
        if (pending && pending.path !== path) { page.setData({ error: "请先重试上次操作或刷新查询。" }); return; }
        pending ??= { path, version, body: JSON.parse(JSON.stringify(body)) as unknown, key: services.createKey() };
        page.setData({ busy: true, error: "", notice: "" }); const current = generation;
        try {
            await services.sessions.request("POST", pending.path, pending.body, pending);
            if (!live || generation !== current || identity !== owner(services)) return;
            pending = null; page.setData({ retryable: false, notice: "操作已保存，等待管理员决定。" });
            if (page.data.selected) {
                const selected = await services.sessions.request("GET", "/api/v1/mini/loans/" + page.data.selected.id) as Loan;
                const template = await subscriptionTemplate(services);
                if (live && generation === current) page.setData({ selected, subscriptionTemplate: template, subscriptionNotice: "" });
            }
            await load(page, current);
        } catch (error) {
            if (live && generation === current) page.setData({ error: message(error), retryable: pending !== null });
            if (live && !services.sessions.identity) services.navigate("/pages/login/index");
        } finally { if (live && generation === current) page.setData({ busy: false }); }
    };
    const subscribe = async (page: Context, scene: SubscriptionScene) => {
        const row = page.data.selected;
        if (!services || !live || page.data.busy || pending || identity !== owner(services)
            || !row || !page.data.subscriptionTemplate) return;
        const current = generation; page.setData({ busy: true, error: "", subscriptionNotice: "" });
        try {
            const outcome = await subscribeReminder(services, { scene, businessType: "LOAN", businessId: row.id }, page.data.subscriptionTemplate);
            if (live && generation === current) page.setData(subscriptionUpdate(outcome));
        } catch (error) { if (live && generation === current) page.setData({ error: message(error) }); }
        finally { if (live && generation === current) page.setData({ busy: false }); }
    };
    const handlers = {
        data: { busy: false, error: "", notice: "", retryable: false, loans: [], returns: [], selected: null,
            assets: [], selectedAsset: null, returnProgress: null, reason: "", dueDate: "", page: 1, total: 0,
            subscriptionTemplate: "", subscriptionNotice: "", focusedReturn: false,
            scrapEligible: false, scrapNotice: "" } as Data,
        onLoad(options: { assetId?: string }) {
            if (/^[1-9][0-9]{0,18}$/.test(options.assetId ?? "")) focusAssetId = options.assetId!;
        },
        async onShow(this: Context) {
            live = true; const current = ++generation;
            try { services = getServices(); } catch { this.setData({ busy: false, error: "服务未就绪，请联系企业管理员。" }); return; }
            const next = owner(services);
            if (identity !== next) { if (identity) focusAssetId = ""; identity = next; pending = null;
                this.setData({ loans: [], returns: [], assets: [], selected: null, selectedAsset: null, returnProgress: null,
                    reason: "", dueDate: "", page: 1, retryable: false, subscriptionTemplate: "", subscriptionNotice: "",
                    scrapEligible: false, scrapNotice: "" }); }
            this.setData({ busy: true, error: "" });
            try { await load(this, current); }
            catch (error) { if (live && generation === current) this.setData({ error: message(error) });
                if (live && !services.sessions.identity) services.navigate("/pages/login/index"); }
            finally { if (live && generation === current) this.setData({ busy: false }); }
        },
        onHide(this: Context) { live = false; generation++; this.setData({ returnProgress: null }); },
        onUnload() { live = false; generation++; pending = null; focusAssetId = ""; },
        async onShowAllReturnAssets(this: Context) {
            if (!services || this.data.busy || pending) return;
            focusAssetId = "";
            this.setData({ focusedReturn: false, selectedAsset: null, page: 1 });
            await handlers.onRefresh.call(this);
        },
        async onReturnProgress(this: Context, event: Selection) {
            if (!services || !live || this.data.busy || pending || identity !== owner(services)
                || !this.data.returns.some(row => row.id === event.currentTarget.dataset.id)) return;
            const current = generation; this.setData({ busy: true, error: "", returnProgress: null,
                missingDate: "", missingTime: "", missingLocation: "", missingCircumstances: "" });
            try {
                const result = await services.sessions.request("GET", "/api/v1/mini/asset-returns/" + event.currentTarget.dataset.id) as AssetReturn;
                if (live && generation === current && identity === owner(services)) this.setData({ returnProgress: result &&
                    { ...result, canRetryLoss: result.followups?.some(item => item.businessType === "LOST_REPORT" && item.missingLossLockVersion != null) === true } });
            } catch (error) { if (live && generation === current) this.setData({ error: message(error), returnProgress: null }); }
            finally { if (live && generation === current) this.setData({ busy: false }); }
        },
        onMissingField(this: Context, event: { currentTarget: { dataset: { field: string } }; detail: { value: string } }) {
            const field = event.currentTarget.dataset.field;
            if (!this.data.busy && !pending && ["missingDate", "missingTime", "missingLocation", "missingCircumstances"].includes(field)) {
                this.setData({ [field]: event.detail.value });
            }
        },
        async onReportMissing(this: Context) {
            if (!services || !live || this.data.busy || pending || identity !== owner(services)) return;
            const row = this.data.returnProgress;
            const followup = row?.followups?.find(item => item.businessType === "LOST_REPORT" && item.missingLossLockVersion != null);
            if (!row?.asset || (!row.canReportMissing && !followup)) return;
            const lastSeenAt = new Date(this.data.missingDate + "T" + this.data.missingTime);
            const lastLocation = this.data.missingLocation?.trim(), circumstances = this.data.missingCircumstances?.trim();
            const reason = this.data.reason.trim();
            if (!Number.isFinite(lastSeenAt.getTime()) || !lastLocation || !circumstances || circumstances.length < 10 || (!followup && !reason)) {
                this.setData({ error: "请填写验收说明、最后见到时间与地点及查找情况。" });
                return;
            }
            const current = generation;
            this.setData({ busy: true });
            try {
                if (!await services.confirm("归还实物缺失", `报失 ${row.asset.assetCode}。原归还及借用责任保留。`)
                    || !live || generation !== current || identity !== owner(services)) return;
            } catch {
                if (live && generation === current) this.setData({ error: "确认未完成，请重新核对。" });
                return;
            } finally {
                if (live && generation === current) this.setData({ busy: false });
            }
            const facts = { lastSeenAt: lastSeenAt.toISOString(), lastLocation, circumstances };
            if (followup && followup.version != null) {
                await mutate(this, `/api/v1/mini/asset-returns/${row.id}/missing-loss`, followup.version,
                    { assetVersion: row.asset.version, lockVersion: followup.missingLossLockVersion, facts });
            } else {
                await mutate(this, `/api/v1/mini/asset-returns/${row.id}/inspect`, row.version,
                    { result: "MISSING", reason, assetVersion: row.asset.version, lockVersion: row.lockVersion, missingLoss: facts });
            }
            if (live && generation === current && !pending) this.setData({ returnProgress: null });
        },
        onOpenMissingLoss(this: Context, event: Selection) {
            const report = event.currentTarget.dataset.id;
            if (!services || !live || this.data.busy || pending || identity !== owner(services)
                || !/^[1-9][0-9]*$/.test(report) || !this.data.returnProgress?.followups?.some(item => item.lossReport?.reportId === report)) return;
            services.navigate("/pages/loss-reports/index?id=" + report);
        },
        async onResubmitLossReturn(this: Context) {
            if(!services||!live||this.data.busy||pending||identity!==owner(services))return;
            const row=this.data.returnProgress;
            if(!row?.lossRecovery||row.returnStatus!=="REJECTED"||!this.data.reason.trim())return;
            if (!await services.confirm("重新送交退库", `重新送交归还单 ${row.id} 的实物退库？原驳回记录保留。是否继续？`)) return;
            const current = generation;
            await mutate(this,`/api/v1/mini/asset-returns/${row.id}/resubmit-loss`,row.version,{approved:false,reason:this.data.reason.trim()});
            if (live && generation === current) this.setData({returnProgress:null});
        },
        async onDeclareUnavailable(this: Context) {
            const row = this.data.returnProgress, reason = this.data.reason.trim();
            if (!live || !services || this.data.busy || pending || identity !== owner(services)
                || !row?.canReportMissing || row.ownershipVersion == null || !reason
                || row.processorAccountId !== services.sessions.identity?.accountId) return;
            await mutate(this, `/api/v1/mini/asset-returns/${row.id}/reassignment/unavailable`, row.version,
                { ownershipVersion: row.ownershipVersion, reason });
        },
        onReason(this: Context, event: Input) { if (!this.data.busy && !pending) this.setData({ reason: event.detail.value }); },
        onDueDate(this: Context, event: Input) { if (!this.data.busy && !pending) this.setData({ dueDate: event.detail.value }); },
        async onSelectAsset(this: Context, event: Selection) {
            if (!services || !live || identity !== owner(services) || this.data.busy || pending) return;
            const asset = this.data.assets.find(row => row.id === event.currentTarget.dataset.id);
            if (!asset) return;
            const current = generation;
            this.setData({ selectedAsset: asset, selected: null, reason: "", scrapEligible: false, scrapNotice: "", busy: true });
            try { await loadScrapEligibility(this, asset, current); }
            finally { if (live && generation === current) this.setData({ busy: false }); }
        },
        onOpenScrap(this: Context) {
            const asset = this.data.selectedAsset;
            if (!services || !live || identity !== owner(services) || this.data.busy || pending
                || !this.data.scrapEligible || asset?.lifecycleStatus !== "IN_USE") return;
            services.navigate(`/pages/scrap-requests/index?assetId=${encodeURIComponent(asset.id)}`);
        },
        async onSelect(this: Context, event: Selection) {
            if (!services || this.data.busy || pending) return;
            this.setData({ busy: true, error: "" }); const current = generation;
            try {
                const selected = await services.sessions.request("GET", "/api/v1/mini/loans/" + event.currentTarget.dataset.id) as Loan;
                const template = await subscriptionTemplate(services);
                if (live && generation === current) this.setData({ selected, selectedAsset: null, dueDate: "", reason: "",
                    scrapEligible: false, scrapNotice: "",
                    subscriptionTemplate: template, subscriptionNotice: "" });
            } catch (error) { if (live && generation === current) this.setData({ error: message(error) }); }
            finally { if (live && generation === current) this.setData({ busy: false }); }
        },
        async onSubscribeProgress(this: Context) { await subscribe(this, "PROGRESS"); },
        async onSubscribeReturn(this: Context) { await subscribe(this, "RETURN"); },
        async onExtend(this: Context) {
            const row = this.data.selected;
            if (!row || !this.data.dueDate || !this.data.reason.trim()) { this.setData({ error: "请选择借用并填写新的归还日期和原因。" }); return; }
            await mutate(this, `/api/v1/mini/loans/${row.id}/extensions`, row.version,
                { expectedReturnDate: this.data.dueDate, reason: this.data.reason.trim() });
        },
        async onReturn(this: Context) {
            const row = this.data.selected;
            const asset = this.data.selectedAsset;
            if ((!row && !asset) || !this.data.reason.trim()) { this.setData({ error: "请选择资产并填写归还原因。" }); return; }
            await mutate(this, "/api/v1/mini/asset-returns", 0,
                { assetId: row ? row.assetId : asset!.id, assetVersion: row ? row.currentAssetVersion : asset!.version,
                    reason: this.data.reason.trim() });
        },
        async onRetry(this: Context) { if (pending) await mutate(this, pending.path, pending.version, pending.body); },
        async onRefresh(this: Context) {
            if (!services || this.data.busy) return;
            this.setData({ busy: true, error: "" }); const current = generation;
            try {
                await load(this, current);
                if (this.data.selected) {
                    const selected = await services.sessions.request("GET", "/api/v1/mini/loans/" + this.data.selected.id) as Loan;
                    const template = await subscriptionTemplate(services);
                    if (live && generation === current) this.setData({ selected, subscriptionTemplate: template, subscriptionNotice: "" });
                }
                if (live && generation === current) { pending = null; this.setData({ retryable: false }); }
            } catch (error) { if (live && generation === current) this.setData({ error: message(error) }); }
            finally { if (live && generation === current) this.setData({ busy: false }); }
        },
        async onNext(this: Context) {
            if (!services || this.data.busy || pending || this.data.page * 20 >= this.data.total) return;
            this.setData({ page: this.data.page + 1, busy: true }); const current = generation;
            try { await load(this, current); } catch (error) { if (live && generation === current) this.setData({ error: message(error) }); }
            finally { if (live && generation === current) this.setData({ busy: false }); }
        },
        async onPrevious(this: Context) {
            if (!services || this.data.busy || pending || this.data.page <= 1) return;
            this.setData({ page: this.data.page - 1, busy: true }); const current = generation;
            try { await load(this, current); } catch (error) { if (live && generation === current) this.setData({ error: message(error) }); }
            finally { if (live && generation === current) this.setData({ busy: false }); }
        },
    };
    return handlers;
}
