package com.fams.contract;

import java.util.List;

import org.springframework.http.MediaType;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.accept.HeaderContentNegotiationStrategy;
import org.springframework.web.context.request.NativeWebRequest;

/** Only explicit opt-in enables the extended v1 wire format. A wildcard keeps existing clients on JSON. */
public final class ResponseFormat {
    public static final String EXTENDED = "application/vnd.fams.v1.1+json";
    public static final MediaType V11 = MediaType.parseMediaType(EXTENDED);

    private ResponseFormat() {}

    public static MediaType select(NativeWebRequest request) throws HttpMediaTypeNotAcceptableException {
        var accepted = new HeaderContentNegotiationStrategy().resolveMediaTypes(request);
        for (var type : accepted) {
            if (type.getQualityValue() == 0) {
                continue;
            }
            if (V11.equalsTypeAndSubtype(type)) {
                return V11;
            }
            if (type.isCompatibleWith(MediaType.APPLICATION_JSON)) {
                return MediaType.APPLICATION_JSON;
            }
        }
        throw new HttpMediaTypeNotAcceptableException(List.of(MediaType.APPLICATION_JSON, V11));
    }
}
