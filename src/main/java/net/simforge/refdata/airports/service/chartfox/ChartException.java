package net.simforge.refdata.airports.service.chartfox;

import org.springframework.http.HttpStatus;

/**
 * An error that goes to the caller as {"error": code, "message": text}.
 */
public class ChartException extends RuntimeException {
    private final HttpStatus status;
    private final String code;
    private final Integer retryAfterSeconds;

    public ChartException(final HttpStatus status, final String code, final String message, final Integer retryAfterSeconds) {
        super(message);
        this.status = status;
        this.code = code;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    static ChartException badRequest(final String message) {
        return new ChartException(HttpStatus.BAD_REQUEST, "bad_request", message, null);
    }

    static ChartException unauthorized(final String message) {
        return new ChartException(HttpStatus.UNAUTHORIZED, "unauthorized", message, null);
    }

    static ChartException notFound(final String message) {
        return new ChartException(HttpStatus.NOT_FOUND, "not_found", message, null);
    }

    static ChartException unavailable(final String message, final Integer retryAfterSeconds) {
        return new ChartException(HttpStatus.SERVICE_UNAVAILABLE, "unavailable", message, retryAfterSeconds);
    }

    static ChartException sourceFailed(final String message) {
        return new ChartException(HttpStatus.BAD_GATEWAY, "source_failed", message, null);
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }

    public Integer getRetryAfterSeconds() {
        return retryAfterSeconds;
    }
}
