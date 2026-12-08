package ch.admin.bj.swiyu.verifier.service.management;

import ch.admin.bj.swiyu.verifier.dto.management.CreateVerificationManagementDto;
import ch.admin.bj.swiyu.verifier.dto.management.VerificationPurposeDto;
import ch.admin.bj.swiyu.verifier.dto.management.dcql.DcqlCredentialDto;
import ch.admin.bj.swiyu.verifier.dto.management.dcql.DcqlCredentialMetaDto;
import ch.admin.bj.swiyu.verifier.dto.management.dcql.DcqlQueryDto;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CreateVerificationManagementValidatorTest {

    @Test
    void validate_shouldThrow_whenRequestIsNull() {
        assertThrows(IllegalArgumentException.class, () -> CreateVerificationManagementValidator.validate(null));
    }

    @Test
    void validate_shouldThrow_whenDCQLQueryIsNull() {
        var request = createRequest(null);
        assertThrows(IllegalArgumentException.class, () -> CreateVerificationManagementValidator.validate(request));
    }

    @Test
    void validate_shouldThrow_whenDcqlQueryHasMultipleCredentials() {
        List<DcqlCredentialDto> credentials = List.of(
                new DcqlCredentialDto(
                        null, // id
                        null, // format
                        true, // multiple
                        new DcqlCredentialMetaDto(null, List.of("vct"), null), // meta
                        null, // claims
                        null, // claimSets
                        null, // requireCryptographicHolderBinding
                        null // trustedAuthorities
                )
        );
        var dcqlQuery = new DcqlQueryDto(credentials, List.of());
        var request = createRequest(dcqlQuery);
        assertThrows(IllegalArgumentException.class, () -> CreateVerificationManagementValidator.validate(request));
    }

    @ParameterizedTest
    @NullAndEmptySource
    void validate_shouldThrow_whenVctValuesAreMissing(List<String> vctValues) {
        List<DcqlCredentialDto> credentials = List.of(
                new DcqlCredentialDto(
                        null, // id
                        null, // format
                        false, // multiple
                        new DcqlCredentialMetaDto(null, vctValues, null), // meta
                        null, // claims
                        null, // claimSets
                        null, // requireCryptographicHolderBinding
                        null // trustedAuthorities
                )
        );
        var dcqlQuery = new DcqlQueryDto(credentials, List.of());
        var request = createRequest(dcqlQuery);
        var exception = assertThrows(IllegalArgumentException.class, () -> CreateVerificationManagementValidator.validate(request));
        assertEquals("meta and vct_values are required", exception.getMessage());
    }

    @Test
    void validate_shouldThrow_whenMetaIsMissing() {
        List<DcqlCredentialDto> credentials = List.of(
                new DcqlCredentialDto(
                        null, // id
                        null, // format
                        false, // multiple
                        null, // meta
                        null, // claims
                        null, // claimSets
                        null, // requireCryptographicHolderBinding
                        null // trustedAuthorities
                )
        );
        var dcqlQuery = new DcqlQueryDto(credentials, List.of());
        var request = createRequest(dcqlQuery);
        var exception = assertThrows(IllegalArgumentException.class, () -> CreateVerificationManagementValidator.validate(request));
        assertEquals("meta and vct_values are required", exception.getMessage());
    }

    @Test
    void validate_shouldNotThrow_whenDcqlQueryIsValid() {
        List<DcqlCredentialDto> credentials = List.of(
                new DcqlCredentialDto(
                        null, // id
                        null, // format
                        false, // multiple
                        new DcqlCredentialMetaDto(null, List.of("vct"), null), // meta
                        null, // claims
                        null, // claimSets
                        null, // requireCryptographicHolderBinding
                        null // trustedAuthorities
                )
        );
        var dcqlQuery = new DcqlQueryDto(credentials, List.of());
        var request = createRequest(dcqlQuery);
        assertDoesNotThrow(() -> CreateVerificationManagementValidator.validate(request));
    }

    @Test
    void validate_shouldThrow_whenVqpsJtiAndVerificationPurposeAreBothProvided() {
        var request = new CreateVerificationManagementDto(
                null,
                null,
                null,
                null,
                null,
                new VerificationPurposeDto("com.example.age", Map.of("default", "Age"), Map.of("default", "Age check")),
                UUID.randomUUID(),
                null
        );

        var exception = assertThrows(
                IllegalArgumentException.class,
                () -> CreateVerificationManagementValidator.validate(request));

        assertEquals("verification_purpose and vqps_jti are mutually exclusive", exception.getMessage());
    }

    private CreateVerificationManagementDto createRequest(DcqlQueryDto dcqlQuery) {
        return new CreateVerificationManagementDto(
                null, // acceptedIssuerDids
                null, // jwtSecuredAuthorizationRequest
                null, // responseMode
                null, // configuration_override
                dcqlQuery,
                null, // verificationPurpose
                null, // vqpsJti
                null // redirectUri
        );
    }

}
