package com.dsh.inkfiles.dav;

import java.io.IOException;

/**
 * A WebDAV / HTTP failure. Pure Java so it can be exercised on the JVM.
 */
public class DavException extends IOException {

    private static final long serialVersionUID = 1L;

    private final int statusCode;

    public DavException(int statusCode, String message) {
        super(message == null ? defaultMessage(statusCode) : (statusCode + " " + message));
        this.statusCode = statusCode;
    }

    public DavException(int statusCode, String message, Throwable cause) {
        super(message == null ? defaultMessage(statusCode) : (statusCode + " " + message), cause);
        this.statusCode = statusCode;
    }

    public DavException(String message, Throwable cause) {
        super(message, cause);
        this.statusCode = -1;
    }

    public int getStatusCode() {
        return statusCode;
    }

    public boolean isAuthError() {
        return statusCode == 401 || statusCode == 403;
    }

    public boolean isNotFound() {
        return statusCode == 404 || statusCode == 410;
    }

    /** Human readable meaning of a status code, used for user-visible errors. */
    public static String defaultMessage(int code) {
        switch (code) {
            case 200: return "OK";
            case 201: return "Created";
            case 204: return "No content";
            case 207: return "Multi-status";
            case 301: return "Moved permanently";
            case 302: return "Found";
            case 304: return "Not modified";
            case 400: return "Bad request";
            case 401: return "Authentication required - check the user name and password";
            case 403: return "Access denied";
            case 404: return "Not found";
            case 405: return "Method not allowed by this server";
            case 409: return "Conflict - the parent collection does not exist";
            case 412: return "Precondition failed";
            case 413: return "Request entity too large";
            case 423: return "Locked";
            case 424: return "Failed dependency";
            case 500: return "Server error";
            case 501: return "This server does not support that WebDAV method";
            case 502: return "Bad gateway";
            case 503: return "Service unavailable";
            case 507: return "Insufficient storage on the server";
            default: return "HTTP error";
        }
    }
}
