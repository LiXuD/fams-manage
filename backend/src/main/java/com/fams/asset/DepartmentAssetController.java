package com.fams.asset;

import com.fams.auth.RequisitionActorContext;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Validated
@Profile("fams-product")
class DepartmentAssetController {
    private final RequisitionActorContext actors;
    private final DepartmentAssetService service;

    DepartmentAssetController(RequisitionActorContext actors, DepartmentAssetService service) {
        this.actors = actors;
        this.service = service;
    }

    @GetMapping("/api/v1/mini/department-assets")
    ResponseEntity<DepartmentAssetService.Page> list(
            @RequestParam(defaultValue = "SHARED") DepartmentAssetService.Scope scope,
            @RequestParam(defaultValue = "1") @Min(1) @Max(1000000) int page) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.list(actors.capture(), scope, page));
    }
}
