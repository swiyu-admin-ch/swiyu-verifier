package ch.admin.bj.swiyu.verifier.infrastructure.web.management;

import ch.admin.bj.swiyu.verifier.AbstractMockMvcIT;
import ch.admin.bj.swiyu.verifier.dto.management.CreateVerificationManagementDto;
import ch.admin.bj.swiyu.verifier.dto.management.dcql.DcqlClaimDto;
import ch.admin.bj.swiyu.verifier.dto.management.dcql.DcqlCredentialDto;
import ch.admin.bj.swiyu.verifier.dto.management.dcql.DcqlQueryDto;
import ch.admin.bj.swiyu.verifier.service.management.fixtures.ApiFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.MethodArgumentNotValidException;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static ch.admin.bj.swiyu.verifier.common.DcqlTestHelper.DC_SD_JWT_CREDENTIAL_FORMAT;
import static ch.admin.bj.swiyu.verifier.service.management.fixtures.ApiFixtures.*;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Transactional
class VerifierManagementControllerIT extends AbstractMockMvcIT {

    private static final String BASE_URL = "/management/api/verifications";

    @Autowired
    protected MockMvc mvc;

    private final List<String> issuerDIDs = List.of(UUID.randomUUID().toString());


    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("application.security.monitoring.oauth-resource-server-enabled", () -> "false");
        registry.add("application.security.management.oauth-resource-server-enabled", () -> "false");
    }

    /**
     * A credential query without vct_values must be rejected as bad request instead of failing with a server error
     */
    @Test
    void testCreateOffer_withoutVctValues_thenThrowBadRequest() throws Exception {
        var request = """
                {
                  "dcql_query": {
                    "credentials": [
                      {
                        "id": "my_credential",
                        "format": "dc+sd-jwt",
                        "meta": {}
                      }
                    ]
                  }
                }
                """;

        mvc.perform(post(BASE_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error_description").value(containsString("meta and vct_values are required")));
    }

    /**
     * Test to check if not supported fields are validated
     */
    @Test
    void testCreateOffer_blockedDcqlProperties_thenThrowBadRequest() throws Exception {

        var dqclQuery = getDqclQuery();

        var request = CreateVerificationManagementDto.builder()
                .dcqlQuery(dqclQuery)
                .acceptedIssuerDids(List.of(UUID.randomUUID().toString()))
                .build();

        mvc.perform(post(BASE_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(new ObjectMapper().writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error_description").value(
                        containsString("claimSets: The claim_sets field is not yet supported")
                ))
                .andExpect(jsonPath("$.error_description").value(
                        containsString("'multiple' is not supported and must be false or omitted")
                ))
                .andReturn();
    }

    @Test
        void testCreateOffer_withDcqlQuery_thenSuccess() throws Exception {

                // Build a minimal DCQL query DTO
                var request = createVerificationManagementWithDcqlQueryDto(getDcqlQueryForListDto(), issuerDIDs);

                mvc.perform(post(BASE_URL)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(new ObjectMapper().writeValueAsString(request)))
                                .andExpect(status().isOk())
                                .andReturn();
        }

        @Test
        void testCreateOffer_withDcqlQueryWithoutResponseMode_thenSuccess() throws Exception {

                // Build a minimal DCQL query DTO
                var request = createVerificationManagementWithoutResponseMode(issuerDIDs, getDcqlQueryForListDto());

                mvc.perform(post(BASE_URL)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(new ObjectMapper().writeValueAsString(request)))
                                .andExpect(status().isOk())
                                .andReturn();
        }

        @Test
        void testCreateOffer_withComplexDcqlQuery_thenSuccess() throws Exception {
                List<Object> nullContainingList = new ArrayList<>();
                nullContainingList.add("degrees");
                nullContainingList.add(null);
                nullContainingList.add("type");
                var claims = List.of(
                                new DcqlClaimDto("allArray", nullContainingList, null), // Select all elements of array
                                new DcqlClaimDto("title", List.of("degrees", 1, "title"), null), // Select first element of
                                                                                              // array
                                new DcqlClaimDto("selection", List.of("first", "second", "third"), null) // Just selecting
                                                                                                  // something a bit
                                                                                                  // deeper
                );
                var request = createVerificationManagementWithDcqlQueryDto(ApiFixtures.createDcqlQueryDto(claims), issuerDIDs);
                mvc.perform(post(BASE_URL)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(new ObjectMapper().writeValueAsString(request)))
                                .andExpect(status().isOk());
        }

        @Test
        void testCreateOffer_withComplexDcqlQueryIncludingIllegalValue_thenMethodArgumentNotValid() throws Exception {
                List<Object> nullContainingList = new ArrayList<>();
                nullContainingList.add("degrees");
                nullContainingList.add(null);
                nullContainingList.add("type");
                nullContainingList.add(false); // Booleans not allowed
                var claims = List.of(
                                new DcqlClaimDto(null, nullContainingList, null), // Select all elements of array
                                new DcqlClaimDto(null, List.of("degrees", 1, "title"), null), // Select first element of
                                                                                              // array
                                new DcqlClaimDto(null, List.of("first", "second", "third"), null) // Just selecting
                                                                                                  // something a bit
                                                                                                  // deeper
                );
                var request = createVerificationManagementWithDcqlQueryDto(ApiFixtures.createDcqlQueryDto(claims), issuerDIDs);
                mvc.perform(post(BASE_URL)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(new ObjectMapper().writeValueAsString(request)))
                                .andExpect(status().is4xxClientError())
                                .andExpect(result -> assertEquals(
                                                MethodArgumentNotValidException.class,
                                                result.getResolvedException().getClass()))
                                .andReturn();
        }

    private DcqlQueryDto getDqclQuery() {
        var credential = new DcqlCredentialDto(
                "identity_credential_dcql",
                DC_SD_JWT_CREDENTIAL_FORMAT,
                true,
                getValidDCQLMetaDataDto(),
                List.of(
                        new DcqlClaimDto(null, List.of("first_name"), null),
                        new DcqlClaimDto(null, List.of("last_name"),null)
                ),
                List.of(List.of("test")),
                true,
                List.of()
        );

        var dqclQuery = new DcqlQueryDto(
                List.of(credential),
                List.of()
        );
        return dqclQuery;
    }
}