package ch.admin.bj.swiyu.verifier.dto.management;

import ch.admin.bj.swiyu.verifier.dto.management.dcql.DcqlQueryDto;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.annotation.Nullable;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;

import java.net.URI;
import java.util.List;
import java.util.UUID;

@Builder
@Schema(name = "CreateVerificationManagement")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record CreateVerificationManagementDto(

        @Valid
        @Nullable
        @Schema(description = """
                Deprecated, use the 'trusted_authorities' of the DCQL credential queries instead.
                List of dids from issuers whose credentials are accepted for this verification.
                Will be evaluated before trust anchor.
                If neither accepted_issuer_dids nor a Trust Anchor is configured, all presentations are rejected.
                For credential queries without trusted authorities, the dids are added as trusted authorities of type 'did'.
                """, deprecated = true, example = """
                ["did:webvh:QmPoeRRafAuWdfhExchuAdKqVp9bdmUd3jNLPHagzL4qjg:example.com"]
                """)
        @Deprecated(since = "5.2.0")
        @JsonProperty("accepted_issuer_dids")
        List<String> acceptedIssuerDids,

        @Schema(description = "Toggle whether the request-object is available as plain object or" +
                "as jwt object signed by the verifier as additional security measure")
        @Valid
        @JsonProperty("jwt_secured_authorization_request")
        @Deprecated(forRemoval = true)
        Boolean jwtSecuredAuthorizationRequest,

        @Schema(description = """
                Requested Response Mode from the wallet to the verifier.
                <ul>
                <li>direct_post - the wallet sends a clear text response</li>
                <li>direct_post.jwt - the wallet sends an encrypted response</li>
                </ul>""")
        @JsonProperty(value = "response_mode", defaultValue = "direct_post")
        // TODO Once the Ecosystem broadly supports JWE, we should use direct_post_jwt as default value
        ResponseModeTypeDto responseMode,

        @Schema(description = "Optional Parameter to override configured parameters, such as the DID used or the HSM key used in singing the request object",
                example = """
                {}
                """)
        @Valid
        @JsonProperty("configuration_override")
        ConfigurationOverrideDto configuration_override,

        @Valid
        @NotNull
        @JsonProperty("dcql_query")
        DcqlQueryDto dcqlQuery,

        @Valid
        @Schema(description = "Optional transparency metadata for registration at the TMS. " +
                "When present, the verifier registers the DCQL query and injects the resulting vqPS " +
                "into subsequent Authorization Requests.")
        @JsonProperty("verification_purpose")
        VerificationPurposeDto verificationPurpose,

        @Schema(description = "JTI of an already-published vqPS. Mutually exclusive with verification_purpose.")
        @JsonProperty("vqps_jti")
        UUID vqpsJti,

        @RedirectUri
        @Schema(description = "Optional absolute URI to redirect the user after the verification process. Must contain a session_nonce parameter.",
                example = "https://example.com/redirect?session_nonce=12345")
        @JsonProperty("redirect_uri")
        URI redirectURI
) {
}