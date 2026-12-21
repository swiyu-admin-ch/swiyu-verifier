package ch.admin.bj.swiyu.verifier.service.oid4vp;

import ch.admin.bj.swiyu.sdjwtutil.SdJwtConstants;
import ch.admin.bj.swiyu.verifier.domain.management.Management;
import ch.admin.bj.swiyu.verifier.domain.management.ResponseSpecification;
import ch.admin.bj.swiyu.verifier.dto.management.ResponseModeTypeDto;
import ch.admin.bj.swiyu.verifier.dto.metadata.JwkSetDto;
import ch.admin.bj.swiyu.verifier.dto.metadata.OpenIdClientMetadataVpFormatSdJwt;
import ch.admin.bj.swiyu.verifier.dto.metadata.OpenIdClientMetadataVpFormatsSupported;
import ch.admin.bj.swiyu.verifier.dto.metadata.OpenidClientMetadataDto;
import ch.admin.bj.swiyu.verifier.service.OpenIdClientMetadataConfiguration;
import ch.admin.bj.swiyu.verifier.service.management.ManagementMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class MetadataService {

    private final OpenIdClientMetadataConfiguration openIdClientMetadataConfiguration;
    private final ObjectMapper objectMapper;

    public OpenidClientMetadataDto getOpenidClientMetadataForManagementEntity(Management mgmt, ResponseSpecification responseSpecification) {

        // create deep copy of metadata to not bother with the metadata bean
        var clientMetadataClone = getOpenidClientMetadata();

        // Force set supported signing algorithms to technically known algorithms
        clientMetadataClone.setVpFormatsSupported(getVerifiablePresentationSigningAlgorithm());

        // Enrich client metadata for DIRECT_POST_JWT response mode as required by the protocol
        addDirectPostJWTConfigIfNecessary(
                clientMetadataClone,
                ManagementMapper.toResponseModeDto(responseSpecification.getResponseModeType()),
                responseSpecification.getJwks() != null ? ManagementMapper.toJWKSetDto(responseSpecification.getJwks()) : null,
                responseSpecification.getEncryptedResponseEncValuesSupported());

        // Build a per-request copy of client_metadata so that per-verification overrides
        // (e.g. client_name, logo_uri, client_id) never mutate the global singleton map.
        overrideDefaultsIfNecessary(clientMetadataClone, mgmt.getConfigurationOverride().clientMetadata());
        return clientMetadataClone;
    }

    private OpenIdClientMetadataVpFormatsSupported getVerifiablePresentationSigningAlgorithm() {
        List<String> acceptedAlgorithms = SdJwtConstants.ACCEPTED_TYP_VALUES.stream().toList();
        return new OpenIdClientMetadataVpFormatsSupported(new OpenIdClientMetadataVpFormatSdJwt(acceptedAlgorithms, acceptedAlgorithms));
    }

    public OpenidClientMetadataDto getOpenidClientMetadata() {
        var clientMetadata = openIdClientMetadataConfiguration.getVerifierMetadata();

        // create deep copy of metadata to not bother with the metadata bean
        return deepCopy(clientMetadata);
    }

    public OpenidClientMetadataDto deepCopy(OpenidClientMetadataDto original) {
        return objectMapper.convertValue(original, OpenidClientMetadataDto.class);
    }

    public void overrideDefaultsIfNecessary(OpenidClientMetadataDto metadata, Map<String, String> overrides) {
        if (overrides != null && !overrides.isEmpty()) {
            var additionalProps = metadata.getAdditionalProperties();
            HashMap<String, Object> patchedProps = additionalProps != null ? new HashMap<>(additionalProps) : new HashMap<>();
            patchedProps.putAll(overrides);
            metadata.setAdditionalProperties(patchedProps);
        }
    }

    public void addDirectPostJWTConfigIfNecessary(OpenidClientMetadataDto metadata,
                                                  ResponseModeTypeDto responseModeType,
                                                  JwkSetDto jwkSetDto,
                                                  List<String> encryptedResponseEncValuesSupported) {
        if (ResponseModeTypeDto.DIRECT_POST_JWT.equals(responseModeType)) {
            metadata.setJwks(jwkSetDto);
            metadata.setEncryptedResponseEncValuesSupported(encryptedResponseEncValuesSupported);
        }
    }
}