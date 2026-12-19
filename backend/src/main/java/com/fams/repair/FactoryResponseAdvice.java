package com.fams.repair;

import com.fams.contract.ResponseFormat;

import org.springframework.context.annotation.Profile;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** Adapt only the already authorized response, never the persisted idempotency receipt or domain view. */
@Profile("fams-product")
@RestControllerAdvice(assignableTypes = {RepairFactoryController.class, RepairFactoryEvidenceController.class})
class FactoryResponseAdvice implements ResponseBodyAdvice<Object> {
    private final ObjectMapper mapper;

    FactoryResponseAdvice(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public boolean supports(MethodParameter method, Class<? extends HttpMessageConverter<?>> converter) {
        return method.getParameterType() == RepairViews.FactoryDetail.class
                || method.getParameterType() == RepairViews.FactoryReply.class;
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter method, MediaType type,
            Class<? extends HttpMessageConverter<?>> converter, ServerHttpRequest request,
            ServerHttpResponse response) {
        response.getHeaders().add(HttpHeaders.VARY, HttpHeaders.ACCEPT);
        if (body == null || ResponseFormat.V11.equalsTypeAndSubtype(type)) {
            return body;
        }
        ObjectNode legacy = mapper.valueToTree(body);
        if (legacy.path("costSummary").isNull()) {
            legacy.remove("costSummary");
        }
        for (String field : new String[]{"scope", "pendingScope", "approvedScope"}) {
            if (legacy.path(field) instanceof ObjectNode scope) {
                if (scope.path("costPolicy").isNull()) {
                    scope.remove("costPolicy");
                }
                if (scope.path("requestReason").isNull()) {
                    scope.put("requestReason", "已隐藏");
                }
                if (scope.path("requestBasis").isNull()) {
                    scope.putObject("requestBasis");
                }
            }
        }
        return legacy;
    }
}
