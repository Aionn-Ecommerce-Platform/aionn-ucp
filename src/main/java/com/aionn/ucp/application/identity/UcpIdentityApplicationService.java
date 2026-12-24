package com.aionn.ucp.application.identity;

import com.aionn.ucp.adapter.rest.dto.identity.UcpIdentityModels.UcpIdentityLinkRequest;
import com.aionn.ucp.adapter.rest.dto.identity.UcpIdentityModels.UcpIdentityLinkResponse;
import com.aionn.ucp.application.port.out.UcpIdentityLinkPort;
import com.aionn.ucp.domain.exception.UcpProtocolException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;


@Slf4j
@Service
@RequiredArgsConstructor
public class UcpIdentityApplicationService {

        private final UcpIdentityLinkPort identityLinkPort;


        public UcpIdentityLinkResponse linkIdentity(UcpIdentityLinkRequest request, String callerUserId) {
                return linkIdentity(request, callerUserId, null);
        }





        public UcpIdentityLinkResponse linkIdentity(UcpIdentityLinkRequest request, String callerUserId,
                        String callerPlatformId) {
                boolean customerCaller = callerUserId != null && callerUserId.equals(request.customerId());
                boolean platformCaller = callerUserId == null && callerPlatformId != null
                                && callerPlatformId.equals(request.platformId());
                if (!customerCaller && !platformCaller) {
                        log.warn("Access denied: Caller user='{}' platform='{}' cannot link identity for customer '{}'",
                                        callerUserId, callerPlatformId, request.customerId());
                        throw new UcpProtocolException(403, "access_denied",
                                        "Caller is not authorized to link identity for customer: "
                                                        + request.customerId(),
                                        "error");
                }

                Optional<UcpIdentityLinkResponse> existing = identityLinkPort.findByPlatformAndSubject(
                                request.platformId(), request.platformSubject());
                if (existing.isPresent() && !existing.get().customerId().equals(request.customerId())) {
                        log.warn("Conflict: Platform subject '{}::{}' is already bound to another customer",
                                        request.platformId(), request.platformSubject());
                        throw new UcpProtocolException(409, "identity_conflict",
                                        "Platform identity is already bound to another customer account", "error");
                }

                log.info("Linking platform '{}' subject '{}' to customer '{}'",
                                request.platformId(), request.platformSubject(), request.customerId());
                return identityLinkPort.saveLink(request);
        }


        /** Links that belong to the signed-in customer, so they can review and revoke them. */
        public List<UcpIdentityLinkResponse> listLinksForCustomer(String callerUserId) {
                if (callerUserId == null || callerUserId.isBlank()) {
                        throw new UcpProtocolException(403, "access_denied",
                                        "Listing identity links requires a signed-in customer", "error");
                }
                return identityLinkPort.findAllByCustomerId(callerUserId);
        }

        public UcpIdentityLinkResponse getLink(String platformId, String platformSubject, String callerUserId) {
                return getLink(platformId, platformSubject, callerUserId, null);
        }

        public UcpIdentityLinkResponse getLink(String platformId, String platformSubject, String callerUserId,
                        String callerPlatformId) {
                return identityLinkPort.findByPlatformAndSubject(platformId, platformSubject)
                                .filter(l -> isAuthorized(l, callerUserId, callerPlatformId))
                                .orElseThrow(() -> new UcpProtocolException(404, "link_not_found",
                                                "Identity link not found for platform: " + platformId + ", subject: "
                                                                + platformSubject,
                                                "error"));
        }

        public void revokeLink(String platformId, String platformSubject, String callerUserId) {
                revokeLink(platformId, platformSubject, callerUserId, null);
        }

        public void revokeLink(String platformId, String platformSubject, String callerUserId,
                        String callerPlatformId) {
                identityLinkPort.findByPlatformAndSubject(platformId, platformSubject)
                                .filter(l -> isAuthorized(l, callerUserId, callerPlatformId))
                                .orElseThrow(() -> new UcpProtocolException(404, "link_not_found",
                                                "Identity link not found for platform: " + platformId + ", subject: "
                                                                + platformSubject,
                                                "error"));

                identityLinkPort.revokeLink(platformId, platformSubject);
                log.info("Successfully revoked identity link for platform '{}' subject '{}'", platformId,
                                platformSubject);
        }

        private static boolean isAuthorized(UcpIdentityLinkResponse link, String callerUserId,
                        String callerPlatformId) {
                if (callerUserId != null) {
                        return callerUserId.equals(link.customerId());
                }
                return callerPlatformId != null && callerPlatformId.equals(link.platformId());
        }
}
