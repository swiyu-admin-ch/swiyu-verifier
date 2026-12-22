package ch.admin.bj.swiyu.verifier.infrastructure.web;

import ch.admin.bj.swiyu.verifier.dto.ApiErrorDto;
import ch.admin.bj.swiyu.verifier.dto.VerificationErrorResponseDto;
import ch.admin.bj.swiyu.verifier.common.exception.ConfigurationException;
import ch.admin.bj.swiyu.verifier.common.exception.ProcessClosedException;
import ch.admin.bj.swiyu.verifier.common.exception.VerificationException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.AllArgsConstructor;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.tomcat.util.http.InvalidParameterException;
import org.jetbrains.annotations.NotNull;
import org.springframework.beans.InvalidPropertyException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.io.IOException;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.stream.Collectors;

import static ch.admin.bj.swiyu.verifier.service.oid4vp.VerificationMapper.toVerificationErrorResponseDto;
import static java.util.Objects.nonNull;
import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.CONTENT_TOO_LARGE;
import static org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR;

/**
 * Default REST exception handler. Handles exceptions that are same for any controller.
 */
@RestControllerAdvice
@AllArgsConstructor
@Slf4j
public class DefaultExceptionHandler extends ResponseEntityExceptionHandler {

    @NotNull
    private ResponseEntity<Object> createBadRequestResponse(Exception e, String acceptHeader) {
        String responseMessage = nonNull(e.getMessage()) ? e.getMessage() : "Bad request";
        log.debug("invalid request", e);

        var error = ApiErrorDto.builder()
                .status(BAD_REQUEST)
                .errorDescription(responseMessage)
                .build();

        return createResponseEntity(error, acceptHeader);
    }

    private ResponseEntity<Object> createInternalServerErrorResponse(String message, String acceptHeader) {
        var error = ApiErrorDto.builder()
                .status(INTERNAL_SERVER_ERROR)
                .errorDescription(message)
                .build();
        return createResponseEntity(error, acceptHeader);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Object> handleException(Exception e, HttpServletRequest r) {
        if (e instanceof HttpRequestMethodNotSupportedException) {
            return createBadRequestResponse(e, getAcceptHeader(r));
        }
        log.error("Unhandled exception occured for uri {}", r.getRequestURL(), e);

        return createInternalServerErrorResponse("Internal Server Error. Please check again later", getAcceptHeader(r));
    }

    /**
     * Override default MethodArgumentNotValidException handling to provide a more detailed error message.
     * Triggered when an object fails @Valid validation.
     * Shows the exact fields and the reason for the validation failure.
     */
    @NotNull
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex, @NonNull HttpHeaders headers, @NonNull HttpStatusCode status, @NonNull WebRequest request) {

        var fieldErrors = ex.getBindingResult().getFieldErrors().stream().map(error -> String.format("%s: %s", error.getField(), error.getDefaultMessage())).sorted().collect(Collectors.joining(", "));

        var globalErrors = ex.getBindingResult().getGlobalErrors().stream().map(error -> String.format("%s: %s", error.getObjectName(), error.getDefaultMessage())).sorted().collect(Collectors.joining(", "));

        var combinedErrors = java.util.stream.Stream.of(fieldErrors, globalErrors)
                .filter(s -> !s.isBlank())
                .collect(Collectors.joining(", "));

        log.info("Received bad request. Details: {}", combinedErrors);

        var error = ApiErrorDto.builder()
                .status(BAD_REQUEST)
                .errorDescription(combinedErrors)
                .build();

        return new ResponseEntity<>(error, error.getStatus());
    }

    @ExceptionHandler({IllegalArgumentException.class,
            // Handle invalid property exceptions during controller method invocation
            InvalidPropertyException.class,})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ResponseEntity<Object> handleIllegalArgumentException(IllegalArgumentException e, WebRequest r) {
        return createBadRequestResponse(e, getAcceptHeader(r));
    }

    @ExceptionHandler(IOException.class)
    public ResponseEntity<Object> handleBrokenPipeException(IOException ex, WebRequest r) {
        if (ex.getMessage() != null && ex.getMessage().contains("Broken pipe")) {
            // This is most likely a wrapped client abort exception meaning the client has already disconnected
            // Because there's no point in returning a response null is returned
            log.debug("Client aborted connection", ex);
            return null;
        }
        log.error("Unhandled IO exception occurred", ex);

        return createInternalServerErrorResponse(ex.getMessage(), getAcceptHeader(r));
    }

    @ExceptionHandler(MultipartException.class)
    public ResponseEntity<Object> handleUnexpectedStreamClosing(MultipartException ex, WebRequest r) {
        if (ex.getMessage() != null && ex.getMessage().contains("Stream ended unexpectedly")) {
            log.debug("Stream ended unexpectedly", ex);
            return createBadRequestResponse(ex, getAcceptHeader(r));
        }
        log.error("Unhandled MultipartException exception occurred", ex);

        return createInternalServerErrorResponse(ex.getMessage(), getAcceptHeader(r));
    }

    /**
     * Handles request parameters that Tomcat could not parse, most notably a form-encoded body larger than
     * {@code server.tomcat.max-http-form-post-size} ({@code MAX_FORM_POST_SIZE}).
     *
     * <p>Tomcat raises this exception lazily, when the parameters are first read during argument binding, and
     * attaches the HTTP status it considers appropriate: {@code 413 Content Too Large} for an oversized body and
     * {@code 400 Bad Request} for other parsing failures. These are client errors and must not be reported as
     * {@code 500 Internal Server Error}.</p>
     *
     * <p>Tomcat's message may quote the offending parameter, e.g. a VP token, so it is neither logged nor returned
     * to the client.</p>
     *
     * @param ex the parameter parsing exception raised by Tomcat
     * @return a {@code 413} response for an oversized body, a {@code 400} response otherwise
     */
    @ExceptionHandler(InvalidParameterException.class)
    public ResponseEntity<Object> handleInvalidParameterException(InvalidParameterException ex, WebRequest r) {
        var tooLarge = ex.getErrorCode() == CONTENT_TOO_LARGE.value();
        log.info("Rejected request with unparsable parameters ({}), {}",
                tooLarge ? "body too large" : "malformed", r.getDescription(false));

        var error = ApiErrorDto.builder()
                .status(tooLarge ? CONTENT_TOO_LARGE : BAD_REQUEST)
                .errorDescription(tooLarge
                        ? "The request body exceeds the maximum allowed size"
                        : "The request parameters could not be parsed")
                .build();
        return createResponseEntity(error, getAcceptHeader(r));
    }

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Object> handleNoSuchElementException(NoSuchElementException ex, WebRequest r) {

        var error = ApiErrorDto.builder()
                .status(HttpStatus.NOT_FOUND)
                .errorDescription(ex.getMessage())
                .build();

        return createResponseEntity(error, getAcceptHeader(r));
    }

    @ExceptionHandler(ProcessClosedException.class)
    public ResponseEntity<Object> handleProcessAlreadyClosedException(ProcessClosedException ex, WebRequest r) {
        var error = ApiErrorDto.builder()
                .status(HttpStatus.GONE)
                .errorDescription(ex.getMessage())
                .build();

        return createResponseEntity(error, getAcceptHeader(r));
    }

    /**
     * Handles server-side misconfiguration errors (e.g. a verifier DID that could not be resolved
     * from either the static configuration or a per-request {@code configuration_override}).
     *
     * <p>Unlike client input errors, a {@link ConfigurationException} indicates a problem on the
     * verifier side, so it is mapped to {@code 500 Internal Server Error}. The specific message is
     * logged at ERROR level to aid operators in diagnosing the misconfiguration, while still being
     * distinguishable from unexpected/unhandled exceptions in the logs.</p>
     *
     * @param ex the configuration exception
     * @return a {@code 500} response with the exception message as error description
     */
    @ExceptionHandler(ConfigurationException.class)
    public ResponseEntity<Object> handleConfigurationException(ConfigurationException ex, WebRequest r) {
        log.error("Verifier configuration error: {}", ex.getMessage(), ex);
        return createInternalServerErrorResponse(ex.getMessage(), getAcceptHeader(r));
    }

    @ExceptionHandler(VerificationException.class)
    ResponseEntity<VerificationErrorResponseDto> handleVerificationException(VerificationException e) {
        var error = toVerificationErrorResponseDto(e);

        log.warn("The received verification presentation could not be verified - caused by {}-{}:{}", error.error(), error.errorCode(), error.errorDescription(), e);
        return new ResponseEntity<>(error, HttpStatus.BAD_REQUEST);
    }

    private boolean acceptsJsonResponse(String acceptHeader) {
        if (StringUtils.isEmpty(acceptHeader)) {
            // Receiver does not care and accepts everything
            return true;
        }
        List<MediaType> mediaTypes = MediaType.parseMediaTypes(acceptHeader);
        return mediaTypes.stream().anyMatch(m ->
                isAcceptingJson(m) || isAcceptingWildCard(m)
        );
    }

    private static boolean isAcceptingJson(MediaType m) {
        return m.equalsTypeAndSubtype(MediaType.APPLICATION_JSON) && m.getQualityValue() != 0;
    }

    private static boolean isAcceptingWildCard(MediaType m) {
        return m.equalsTypeAndSubtype(MediaType.ALL) && m.getQualityValue() != 0;
    }

    private ResponseEntity<Object> createResponseEntity(ApiErrorDto errorDto, String acceptHeader) {
        if (acceptsJsonResponse(acceptHeader)) {
            // Error as application/json
            return new ResponseEntity<>(errorDto, errorDto.getStatus());
        }
        // Error as simple string
        return ResponseEntity.status(errorDto.getStatus()).body(errorDto.getErrorDescription());
    }

    private String getAcceptHeader(WebRequest r) {
        return r.getHeader("Accept");
    }
    private String getAcceptHeader(HttpServletRequest r) {
        return r.getHeader("Accept");
    }
}