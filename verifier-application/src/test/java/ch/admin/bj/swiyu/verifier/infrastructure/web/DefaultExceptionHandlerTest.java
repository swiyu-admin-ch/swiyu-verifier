package ch.admin.bj.swiyu.verifier.infrastructure.web;

import ch.admin.bj.swiyu.verifier.dto.ApiErrorDto;
import ch.admin.bj.swiyu.verifier.common.exception.ConfigurationException;
import ch.admin.bj.swiyu.verifier.common.exception.ProcessClosedException;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.tomcat.util.http.InvalidParameterException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.multipart.MultipartException;

import java.io.IOException;
import java.util.NoSuchElementException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class DefaultExceptionHandlerTest {

    private DefaultExceptionHandler handler;

    @BeforeEach
    void setUp() {
        handler = new DefaultExceptionHandler();
    }

    @ParameterizedTest
    @ValueSource(strings = {"application/json", "application/oauth-authz-req+jwt", "application/oauth-authz-req+jwt, application/json", "*/*"})
    void handleMethodArgumentNotValid_shouldReturnBadRequestResponse(String acceptHeader) {
        var errorMessage = "Bad request.. this is not possible";
        IllegalArgumentException ex = new IllegalArgumentException(errorMessage);

        ResponseEntity<Object> response = handler.handleIllegalArgumentException(ex, mockWebRequest(acceptHeader));

        // Then
        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        if (acceptJsonResponse(acceptHeader)) {
            var apiErrorDto = (ApiErrorDto) response.getBody();

            assertNotNull(response.getBody());
            assertEquals(errorMessage, apiErrorDto.getErrorDescription());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"application/json", "application/oauth-authz-req+jwt", "application/oauth-authz-req+jwt, application/json", "*/*"})
    void handleIllegalArgumentExceptionNoMessage_shouldReturnBadRequestResponse(String acceptHeader) {
        IllegalArgumentException ex = new IllegalArgumentException();

        ResponseEntity<Object> response = handler.handleIllegalArgumentException(ex, mockWebRequest(acceptHeader));

        // Then
        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        if (acceptJsonResponse(acceptHeader)) {
            var apiErrorDto = (ApiErrorDto) response.getBody();
            assertEquals("Bad request", apiErrorDto.getErrorDescription());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"application/json", "application/oauth-authz-req+jwt", "application/oauth-authz-req+jwt, application/json", "*/*"})
    void handleNoSuchElementException_shouldReturnNotFoundResponse(String acceptHeader, CapturedOutput output) {
        var errorMessage = "There is nothing with this ID";
        NoSuchElementException ex = new NoSuchElementException("There is nothing with this ID");

        ResponseEntity<Object> response = handler.handleNoSuchElementException(ex, mockWebRequest(acceptHeader));

        // Then
        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
        if (acceptJsonResponse(acceptHeader)) {
        var apiErrorDto = (ApiErrorDto) response.getBody();
        assertNotNull(response.getBody());
        assertEquals(errorMessage, apiErrorDto.getErrorDescription());
        assertThat(output.getAll()).doesNotContain("ERROR");
        }
    }

    @Test
    void checkDefaultException_shouldReturnInternalServerError(CapturedOutput output) {
        Exception ex = new Exception("This is a test for exception handling");
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURL()).thenReturn(new StringBuffer("http://localhost/test"));

        ResponseEntity<Object> response = handler.handleException(ex, request);

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        ApiErrorDto body = (ApiErrorDto) response.getBody();
        assertNotNull(response.getBody());
        assertEquals("Internal Server Error. Please check again later", body.getErrorDescription());
        assertThat(output.getAll()).contains("ERROR").contains("This is a test for exception handling");
    }

    @Test
    void checkHttpRequestMethodNotSupportedException_shouldReturnInternalServerError(CapturedOutput output) {
        Exception ex = new HttpRequestMethodNotSupportedException("This is a test for exception handling");

        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURL()).thenReturn(new StringBuffer("http://localhost/test"));

        ResponseEntity<Object> response = handler.handleException(ex, request);

        // Then
        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertThat(output.getAll()).doesNotContain("ERROR");
    }

    @ParameterizedTest
    @ValueSource(strings = {"application/json", "application/oauth-authz-req+jwt", "application/oauth-authz-req+jwt, application/json", "*/*"})
    void handleIOExceptionBrokenPipe_shouldReturnNull(String acceptHeader) {
        final String message = "Broken pipe";
        final IOException ex = new IOException(message);
        final ResponseEntity<Object> response = handler.handleBrokenPipeException(ex, mockWebRequest(acceptHeader));

        assertThat(response).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"application/json", "application/oauth-authz-req+jwt", "application/oauth-authz-req+jwt, application/json", "*/*"})
    void handleIOExceptionGeneric_shouldReturnInternalServerError(String acceptHeader) {
        final String message = "Generic IO problem";
        final IOException ex = new IOException(message);
        final ResponseEntity<Object> response = handler.handleBrokenPipeException(ex, mockWebRequest(acceptHeader));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        if (acceptJsonResponse(acceptHeader)) {
            assertThat(response.getBody()).isInstanceOf(ApiErrorDto.class);
            final ApiErrorDto body = (ApiErrorDto) response.getBody();
            assertNotNull(body);
            assertEquals(message, body.getErrorDescription());
        }
    }

    private static boolean acceptJsonResponse(String acceptHeader) {
        return acceptHeader.contains("json") || acceptHeader.contains("/*");
    }

    @ParameterizedTest
    @ValueSource(strings = {"application/json", "application/oauth-authz-req+jwt", "application/oauth-authz-req+jwt, application/json", "*/*"})
    void handleMultipartExceptionStreamEnded_shouldReturnBadRequest(String acceptHeader) {
        final String message = "Stream ended unexpectedly";
        final MultipartException ex = new MultipartException(message);
        final ResponseEntity<Object> response = handler.handleUnexpectedStreamClosing(ex, mockWebRequest(acceptHeader));

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        if (acceptJsonResponse(acceptHeader) || acceptHeader.contains("/*")) {
            assertThat(response.getBody()).isInstanceOf(ApiErrorDto.class);
            final ApiErrorDto body = (ApiErrorDto) response.getBody();
            assertNotNull(body);
            assertEquals(message, body.getErrorDescription());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"application/json", "application/oauth-authz-req+jwt", "application/oauth-authz-req+jwt, application/json", "*/*"})
    void handleMultipartExceptionGeneric_shouldReturnInternalServerError(String acceptHeader) {
        final String message = "Some multipart error";
        final MultipartException ex = new MultipartException(message);
        final ResponseEntity<Object> response = handler.handleUnexpectedStreamClosing(ex, mockWebRequest(acceptHeader));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        if (acceptJsonResponse(acceptHeader)) {
            assertThat(response.getBody()).isInstanceOf(ApiErrorDto.class);
            final ApiErrorDto body = (ApiErrorDto) response.getBody();
            assertNotNull(body);
            assertEquals(message, body.getErrorDescription());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"application/json", "application/oauth-authz-req+jwt", "application/oauth-authz-req+jwt, application/json", "*/*"})
    void handleProcessClosedException_shouldReturnGone(String acceptHeader) {
        final String message = "Verification Process has already been closed.";
        final ProcessClosedException ex = new ProcessClosedException();
        final ResponseEntity<Object> response = handler.handleProcessAlreadyClosedException(ex, mockWebRequest(acceptHeader));

        assertEquals(HttpStatus.GONE, response.getStatusCode());
        if (acceptJsonResponse(acceptHeader)) {
            assertThat(response.getBody()).isInstanceOf(ApiErrorDto.class);
            final ApiErrorDto body = (ApiErrorDto) response.getBody();
            assertNotNull(body);
            assertEquals(message, body.getErrorDescription());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"application/json", "application/oauth-authz-req+jwt", "application/oauth-authz-req+jwt, application/json", "*/*"})
    void handleInvalidParameterException_bodyTooLarge_shouldReturnContentTooLarge(String acceptHeader) {
        final InvalidParameterException ex = new InvalidParameterException(
                "Parameters were not parsed because the size of the posted data was too big.",
                HttpStatus.CONTENT_TOO_LARGE.value());

        final ResponseEntity<Object> response = handler.handleInvalidParameterException(ex, mockWebRequest(acceptHeader));

        assertEquals(HttpStatus.CONTENT_TOO_LARGE, response.getStatusCode());
        if (acceptJsonResponse(acceptHeader)) {
            assertThat(response.getBody()).isInstanceOf(ApiErrorDto.class);
            final ApiErrorDto body = (ApiErrorDto) response.getBody();
            assertNotNull(body);
            assertEquals("The request body exceeds the maximum allowed size", body.getErrorDescription());
        } else {
            assertEquals("The request body exceeds the maximum allowed size", response.getBody());
        }
    }

    @Test
    void handleInvalidParameterException_malformedParameter_shouldReturnBadRequestWithoutParameterValue(CapturedOutput output) {
        final String parameterValue = "eyJhbGciOiJFUzI1NiJ9.secret%zz";
        final InvalidParameterException ex = new InvalidParameterException(
                "Character decoding failed. Parameter [vp_token] with value [%s] has been ignored.".formatted(parameterValue));

        final ResponseEntity<Object> response = handler.handleInvalidParameterException(ex, mockWebRequest(null));

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertThat(response.getBody()).isInstanceOf(ApiErrorDto.class);
        final ApiErrorDto body = (ApiErrorDto) response.getBody();
        assertNotNull(body);
        assertEquals("The request parameters could not be parsed", body.getErrorDescription());
        assertThat(output.getAll()).doesNotContain(parameterValue).doesNotContain("ERROR");
    }

    @Test
    void handleConfigurationException_shouldReturnInternalServerErrorWithMessage(CapturedOutput output) {
        final String message = "No verifier DID available for vqPS submission, scope=test";
        final ConfigurationException ex = new ConfigurationException(message);

        final ResponseEntity<Object> response = handler.handleConfigurationException(ex, mockWebRequest(null));

        assertThat(response.getBody()).isInstanceOf(ApiErrorDto.class);
        final ApiErrorDto body = (ApiErrorDto) response.getBody();
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertNotNull(body);
        assertEquals(message, body.getErrorDescription());
        assertThat(output.getAll()).contains("ERROR").contains(message);
    }

    private WebRequest mockWebRequest(String acceptHeader) {
        var mockRequest = mock(WebRequest.class);
        if(acceptHeader != null) {
            when(mockRequest.getHeader("Accept")).thenReturn(acceptHeader);
        }
        return mockRequest;
    }
}