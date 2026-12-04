import { createDepartmentAssetsPage } from "../../department-assets-page.ts";

Page(createDepartmentAssetsPage(() => getApp().getServices()));
