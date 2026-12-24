package com.aionn.ucp.application.port.out;

import com.aionn.ucp.adapter.rest.dto.identity.UcpIdentityModels.UcpIdentityLinkRequest;
import com.aionn.ucp.adapter.rest.dto.identity.UcpIdentityModels.UcpIdentityLinkResponse;

import java.util.List;
import java.util.Optional;

public interface UcpIdentityLinkPort {

    UcpIdentityLinkResponse saveLink(UcpIdentityLinkRequest request);

    Optional<UcpIdentityLinkResponse> findByPlatformAndSubject(String platformId, String platformSubject);

    Optional<UcpIdentityLinkResponse> findByCustomerId(String customerId);

    /** Every link (active or revoked) that belongs to a customer. */
    default List<UcpIdentityLinkResponse> findAllByCustomerId(String customerId) {
        return findByCustomerId(customerId).map(List::of).orElse(List.of());
    }

    /** Looks a link up by its id; adapters that cannot do so return empty, which denies access. */
    default Optional<UcpIdentityLinkResponse> findByLinkId(String linkId) {
        return Optional.empty();
    }

    boolean revokeLink(String platformId, String platformSubject);
}
