package org.aws.springaiamazonbedrock.exception;

import org.aws.springaiamazonbedrock.model.ErrorResponse;
import org.aws.springaiamazonbedrock.service.BedrockUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class GlobalExceptionHandler {
    private static final Logger LOG = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    public ResponseEntity<ErrorResponse> invalidRequest(Exception exception) {
        if (exception instanceof MethodArgumentNotValidException invalid
                && invalid.getBindingResult().getFieldErrors().stream().anyMatch(e -> e.getField().startsWith("turns"))) {
            return ResponseEntity.badRequest().body(new ErrorResponse(
                    "Supply up to 20 completed turns, each with user text (1 to 4000 characters) and assistant text (1 to 8000 characters)."));
        }
        return ResponseEntity.badRequest().body(new ErrorResponse(
                "Request must contain only a prompt with 1 to 4000 nonblank characters."));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ErrorResponse> methodNotAllowed(HttpRequestMethodNotSupportedException exception) {
        String[] supported = exception.getSupportedMethods();
        String message = supported == null || supported.length == 0
                ? "HTTP method not supported for this endpoint."
                : "Use " + String.join(" or ", supported) + " for this endpoint.";
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .headers(exception.getHeaders())
                .body(new ErrorResponse(message));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ErrorResponse> unsupportedMediaType(HttpMediaTypeNotSupportedException exception) {
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
                .headers(exception.getHeaders())
                .body(new ErrorResponse("Content-Type must be application/json."));
    }

    @ExceptionHandler(BedrockUnavailableException.class)
    public ResponseEntity<ErrorResponse> unavailable(BedrockUnavailableException exception) {
        LOG.warn("Bedrock call failed: {}", exception.getCause().getClass().getSimpleName());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ErrorResponse(exception.getMessage()));
    }
}
