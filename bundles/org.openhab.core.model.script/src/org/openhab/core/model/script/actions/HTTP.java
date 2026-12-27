/*
 * Copyright (c) 2010-2026 Contributors to the openHAB project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.openhab.core.model.script.actions;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Pattern;

import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.http.HttpMethod;
import org.openhab.core.io.net.http.HttpUtil;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemNotFoundException;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.library.types.RawType;
import org.openhab.core.model.script.ScriptServiceUtil;
import org.openhab.core.model.script.engine.action.ActionDoc;
import org.openhab.core.model.script.engine.action.ParamDoc;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * This class provides static methods that can be used in automation rules
 * for sending HTTP requests
 *
 * @author Kai Kreuzer - Initial contribution
 * @author Jan N. Klug - add timeout methods
 * @author Dan Cunningham - add image download methods
 * @author Jimmy Tanagra - add PATCH request methods and DRY refactoring
 * @author Jimmy Tanagra - hardened URL diagnostics for credential safety
 */
public class HTTP {

    /** Constant which represents the content type <code>application/json</code> */
    public static final String CONTENT_TYPE_JSON = "application/json";

    private static Logger logger = LoggerFactory.getLogger(HTTP.class);
    private static final Pattern SAFE_PATH_SEGMENT = Pattern
            .compile("[A-Za-z]+(?:[-_.][A-Za-z]+)*|v?\\d{1,5}(?:\\.\\d{1,3}){0,3}");

    // --- GET Methods ---

    /**
     * Send out a GET-HTTP request. Errors will be logged, success returns response
     *
     * @param url the URL to be used for the GET request.
     * @return the response body or <code>NULL</code> when the request went wrong
     */
    public static String sendHttpGetRequest(String url) {
        return sendHttpGetRequest(url, 5000);
    }

    /**
     * Send out a GET-HTTP request. Errors will be logged, success returns response
     *
     * @param url the URL to be used for the GET request.
     * @param timeout timeout in ms
     * @return the response body or <code>NULL</code> when the request went wrong
     */
    public static String sendHttpGetRequest(String url, int timeout) {
        return executeRequest(HttpMethod.GET.name(), url, timeout);
    }

    /**
     * Send out a GET-HTTP request. Errors will be logged, returned values just ignored.
     *
     * @param url the URL to be used for the GET request.
     * @param headers the HTTP headers to be sent in the request.
     * @param timeout timeout in ms
     * @return the response body or <code>NULL</code> when the request went wrong
     */
    public static String sendHttpGetRequest(String url, Map<String, String> headers, int timeout) {
        return executeRequest(HttpMethod.GET.name(), url, headers, timeout);
    }

    // --- PUT Methods ---

    /**
     * Send out a PUT-HTTP request. Errors will be logged, returned values just ignored.
     *
     * @param url the URL to be used for the PUT request.
     * @return the response body or <code>NULL</code> when the request went wrong
     */
    public static String sendHttpPutRequest(String url) {
        return sendHttpPutRequest(url, 1000);
    }

    /**
     * Send out a PUT-HTTP request. Errors will be logged, returned values just ignored.
     *
     * @param url the URL to be used for the PUT request.
     * @param timeout timeout in ms
     * @return the response body or <code>NULL</code> when the request went wrong
     */
    public static String sendHttpPutRequest(String url, int timeout) {
        return executeRequest(HttpMethod.PUT.name(), url, timeout);
    }

    /**
     * Send out a PUT-HTTP request. Errors will be logged, returned values just ignored.
     *
     * @param url the URL to be used for the PUT request.
     * @param contentType the content type of the given <code>content</code>
     * @param content the content to be send to the given <code>url</code> or <code>null</code> if no content should be
     *            send.
     * @return the response body or <code>NULL</code> when the request went wrong
     */
    public static String sendHttpPutRequest(String url, String contentType, String content) {
        return sendHttpPutRequest(url, contentType, content, 1000);
    }

    /**
     * Send out a PUT-HTTP request. Errors will be logged, returned values just ignored.
     *
     * @param url the URL to be used for the PUT request.
     * @param contentType the content type of the given <code>content</code>
     * @param content the content to be send to the given <code>url</code> or <code>null</code> if no content should be
     *            send.
     * @param timeout timeout in ms
     * @return the response body or <code>NULL</code> when the request went wrong
     */
    public static String sendHttpPutRequest(String url, String contentType, String content, int timeout) {
        return executeRequest(HttpMethod.PUT.name(), url, contentType, content, timeout);
    }

    /**
     * Send out a PUT-HTTP request. Errors will be logged, returned values just ignored.
     *
     * @param url the URL to be used for the PUT request.
     * @param contentType the content type of the given <code>content</code>
     * @param content the content to be send to the given <code>url</code> or <code>null</code> if no content should be
     *            sent.
     * @param headers the HTTP headers to be sent in the request.
     * @param timeout timeout in ms
     * @return the response body or <code>NULL</code> when the request went wrong
     */
    public static String sendHttpPutRequest(String url, String contentType, String content, Map<String, String> headers,
            int timeout) {
        return executeRequest(HttpMethod.PUT.name(), url, contentType, content, headers, timeout);
    }

    // --- POST Methods ---

    /**
     * Send out a POST-HTTP request. Errors will be logged, returned values just ignored.
     *
     * @param url the URL to be used for the POST request.
     * @return the response body or <code>NULL</code> when the request went wrong
     */
    public static String sendHttpPostRequest(String url) {
        return sendHttpPostRequest(url, 1000);
    }

    /**
     * Send out a POST-HTTP request. Errors will be logged, returned values just ignored.
     *
     * @param url the URL to be used for the POST request.
     * @param timeout timeout in ms
     * @return the response body or <code>NULL</code> when the request went wrong
     */
    public static String sendHttpPostRequest(String url, int timeout) {
        return executeRequest(HttpMethod.POST.name(), url, timeout);
    }

    /**
     * Send out a POST-HTTP request. Errors will be logged, returned values just ignored.
     *
     * @param url the URL to be used for the POST request.
     * @param contentType the content type of the given <code>content</code>
     * @param content the content to be send to the given <code>url</code> or <code>null</code> if no content should be
     *            send.
     * @return the response body or <code>NULL</code> when the request went wrong
     */
    public static String sendHttpPostRequest(String url, String contentType, String content) {
        return sendHttpPostRequest(url, contentType, content, 1000);
    }

    /**
     * Send out a POST-HTTP request. Errors will be logged, returned values just ignored.
     *
     * @param url the URL to be used for the POST request.
     * @param contentType the content type of the given <code>content</code>
     * @param content the content to be send to the given <code>url</code> or <code>null</code> if no content should be
     *            send.
     * @param timeout timeout in ms
     * @return the response body or <code>NULL</code> when the request went wrong
     */
    public static String sendHttpPostRequest(String url, String contentType, String content, int timeout) {
        return executeRequest(HttpMethod.POST.name(), url, contentType, content, timeout);
    }

    /**
     * Send out a POST-HTTP request. Errors will be logged, returned values just ignored.
     *
     * @param url the URL to be used for the GET request.
     * @param contentType the content type of the given <code>content</code>
     * @param content the content to be send to the given <code>url</code> or <code>null</code> if no content should be
     *            sent.
     * @param headers the HTTP headers to be sent in the request.
     * @param timeout timeout in ms
     * @return the response body or <code>NULL</code> when the request went wrong
     */
    public static String sendHttpPostRequest(String url, String contentType, String content,
            Map<String, String> headers, int timeout) {
        return executeRequest(HttpMethod.POST.name(), url, contentType, content, headers, timeout);
    }

    // --- PATCH Methods ---

    /**
     * Send out a PATCH-HTTP request. Errors will be logged, returned values just ignored.
     *
     * @param url the URL to be used for the PATCH request.
     * @return the response body or <code>NULL</code> when the request went wrong
     */
    public static String sendHttpPatchRequest(String url) {
        return sendHttpPatchRequest(url, 1000);
    }

    /**
     * Send out a PATCH-HTTP request. Errors will be logged, returned values just ignored.
     *
     * @param url the URL to be used for the PATCH request.
     * @param timeout timeout in ms
     * @return the response body or <code>NULL</code> when the request went wrong
     */
    public static String sendHttpPatchRequest(String url, int timeout) {
        return executeRequest(HttpMethod.PATCH.name(), url, timeout);
    }

    /**
     * Send out a PATCH-HTTP request. Errors will be logged, returned values just ignored.
     *
     * @param url the URL to be used for the PATCH request.
     * @param contentType the content type of the given <code>content</code>
     * @param content the content to be send to the given <code>url</code> or <code>null</code> if no content should be
     *            sent.
     * @return the response body or <code>NULL</code> when the request went wrong
     */
    public static String sendHttpPatchRequest(String url, String contentType, String content) {
        return sendHttpPatchRequest(url, contentType, content, 1000);
    }

    /**
     * Send out a PATCH-HTTP request. Errors will be logged, returned values just ignored.
     *
     * @param url the URL to be used for the PATCH request.
     * @param contentType the content type of the given <code>content</code>
     * @param content the content to be send to the given <code>url</code> or <code>null</code> if no content should be
     *            sent.
     * @param timeout timeout in ms
     * @return the response body or <code>NULL</code> when the request went wrong
     */
    public static String sendHttpPatchRequest(String url, String contentType, String content, int timeout) {
        return executeRequest(HttpMethod.PATCH.name(), url, contentType, content, timeout);
    }

    /**
     * Send out a PATCH-HTTP request. Errors will be logged, returned values just ignored.
     *
     * @param url the URL to be used for the PATCH request.
     * @param contentType the content type of the given <code>content</code>
     * @param content the content to be send to the given <code>url</code> or <code>null</code> if no content should be
     *            sent.
     * @param headers the HTTP headers to be sent in the request.
     * @param timeout timeout in ms
     * @return the response body or <code>NULL</code> when the request went wrong
     */
    public static String sendHttpPatchRequest(String url, String contentType, String content,
            Map<String, String> headers, int timeout) {
        return executeRequest(HttpMethod.PATCH.name(), url, contentType, content, headers, timeout);
    }

    // --- DELETE Methods ---

    /**
     * Send out a DELETE-HTTP request. Errors will be logged, returned values just ignored.
     *
     * @param url the URL to be used for the DELETE request.
     * @return the response body or <code>NULL</code> when the request went wrong
     */
    public static String sendHttpDeleteRequest(String url) {
        return sendHttpDeleteRequest(url, 1000);
    }

    /**
     * Send out a DELETE-HTTP request. Errors will be logged, returned values just ignored.
     *
     * @param url the URL to be used for the DELETE request.
     * @param timeout timeout in ms
     * @return the response body or <code>NULL</code> when the request went wrong
     */
    public static String sendHttpDeleteRequest(String url, int timeout) {
        return executeRequest(HttpMethod.DELETE.name(), url, timeout);
    }

    /**
     * Send out a DELETE-HTTP request. Errors will be logged, returned values just ignored.
     *
     * @param url the URL to be used for the DELETE request.
     * @param headers the HTTP headers to be sent in the request.
     * @param timeout timeout in ms
     * @return the response body or <code>NULL</code> when the request went wrong
     */
    public static String sendHttpDeleteRequest(String url, Map<String, String> headers, int timeout) {
        return executeRequest(HttpMethod.DELETE.name(), url, headers, timeout);
    }

    // --- Image Download Methods ---

    @ActionDoc(text = "downloads an image from a url and updates the Image item's state with it", returns = "true if successful, false otherwise")
    public static boolean setImage(
            @ParamDoc(name = "itemName", text = "the name of the target Image Item") String itemName,
            @ParamDoc(name = "url", text = "the URL of the image") String url) {
        return setImage(itemName, HttpUtil.downloadImage(url));
    }

    @ActionDoc(text = "downloads an image from a url and updates the Image item's state with it", returns = "true if successful, false otherwise")
    public static boolean setImage(
            @ParamDoc(name = "itemName", text = "the name of the target Image Item") String itemName,
            @ParamDoc(name = "url", text = "the URL of the image") String url,
            @ParamDoc(name = "timeout", text = "timeout in milliseconds") int timeout) {
        return setImage(itemName, HttpUtil.downloadImage(url, timeout));
    }

    @ActionDoc(text = "downloads an image from a url and updates the Image item's state with it", returns = "true if successful, false otherwise")
    public static boolean setImage(
            @ParamDoc(name = "itemName", text = "the name of the target Image Item") String itemName,
            @ParamDoc(name = "url", text = "the URL of the image") String url,
            @ParamDoc(name = "maxContentLength", text = "maximum data size in bytes, negative to ignore") long maxContentLength,
            @ParamDoc(name = "timeout", text = "timeout in milliseconds") int timeout) {
        return setImage(itemName, HttpUtil.downloadImage(url, true, maxContentLength, timeout));
    }

    private static boolean setImage(String itemName, RawType raw) {
        if (raw == null) {
            logger.error("Image download failed for item '{}'", itemName);
            return false;
        }
        ItemRegistry registry = ScriptServiceUtil.getItemRegistry();
        if (registry == null) {
            logger.error("Item registry is not available.");
            return false;
        }
        try {
            Item item = registry.getItem(itemName);
            BusEvent.postUpdate(item, raw);
            return true;
        } catch (ItemNotFoundException e) {
            logger.error("Item '{}' does not exist.", itemName);
            return false;
        } catch (IllegalArgumentException e) {
            logger.error("Cannot update item '{}' with image: {}", itemName, e.getMessage());
            return false;
        }
    }

    private static String executeRequest(String method, String url, int timeout) {
        try {
            return HttpUtil.executeUrl(method, url, timeout);
        } catch (IOException e) {
            logRequestError(method, url, e);
        }
        return null;
    }

    private static String executeRequest(String method, String url, Map<String, String> headers, int timeout) {
        try {
            Properties headerProperties = new Properties();
            if (headers != null) {
                headerProperties.putAll(headers);
            }
            return HttpUtil.executeUrl(method, url, headerProperties, null, null, timeout);
        } catch (IOException e) {
            logRequestError(method, url, e);
        }
        return null;
    }

    private static String executeRequest(String method, String url, String contentType, String content, int timeout) {
        try {
            ByteArrayInputStream contentStream = content != null
                    ? new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8))
                    : null;
            return HttpUtil.executeUrl(method, url, contentStream, contentType, timeout);
        } catch (IOException e) {
            logRequestError(method, url, e);
        }
        return null;
    }

    private static String executeRequest(String method, String url, String contentType, String content,
            Map<String, String> headers, int timeout) {
        try {
            Properties headerProperties = new Properties();
            if (headers != null) {
                headerProperties.putAll(headers);
            }
            ByteArrayInputStream contentStream = content != null
                    ? new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8))
                    : null;
            return HttpUtil.executeUrl(method, url, headerProperties, contentStream, contentType, timeout);
        } catch (IOException e) {
            logRequestError(method, url, e);
        }
        return null;
    }

    private static void logRequestError(String method, String url, IOException exception) {
        String exceptionMessage = exceptionMessageForLogging(exception);
        if (exceptionMessage == null) {
            logger.error("Fatal transport error executing {} request to '{}'", method, urlForLogging(url));
        } else {
            logger.error("Fatal transport error executing {} request to '{}': {}", method, urlForLogging(url),
                    exceptionMessage);
        }
    }

    static @Nullable String exceptionMessageForLogging(IOException exception) {
        Throwable cause = exception;
        while (cause != null) {
            if (cause instanceof URISyntaxException) {
                return null;
            }
            cause = cause.getCause();
        }
        return exception.getMessage();
    }

    static String urlForLogging(@Nullable String url) {
        if (url == null) {
            return "[null URL]";
        }
        try {
            URI uri = new URI(url);
            if (uri.getHost() == null) {
                return "[URL has no valid host: " + sanitizeRawUrl(uri.toString()) + "]";
            }
            String authority = uri.getRawAuthority();
            if (uri.getRawUserInfo() != null) {
                authority = "***@" + authority.substring(authority.lastIndexOf('@') + 1);
            }
            String scheme = uri.getScheme() == null ? "" : uri.getScheme() + ":";
            String path = uri.getRawPath() == null ? "" : uri.getRawPath();
            return scheme + "//" + authority + maskPath(path);
        } catch (URISyntaxException e) {
            return "[malformed URL: " + sanitizeRawUrl(url) + " (" + e.getReason() + ")]";
        }
    }

    private static String sanitizeRawUrl(String url) {
        int end = url.length();
        int queryStart = url.indexOf('?');
        int fragmentStart = url.indexOf('#');
        if (queryStart >= 0) {
            end = Math.min(end, queryStart);
        }
        if (fragmentStart >= 0) {
            end = Math.min(end, fragmentStart);
        }
        String safeUrl = url.substring(0, end);

        int schemeSeparator = safeUrl.indexOf("://");
        int authorityStart = schemeSeparator >= 0 ? schemeSeparator + 3 : safeUrl.startsWith("//") ? 2 : -1;
        if (authorityStart >= 0) {
            int authorityEnd = safeUrl.indexOf('/', authorityStart);
            if (authorityEnd < 0) {
                authorityEnd = safeUrl.length();
            }
            int userInfoEnd = safeUrl.lastIndexOf('@', authorityEnd);
            if (userInfoEnd >= authorityStart) {
                safeUrl = safeUrl.substring(0, authorityStart) + "***@" + safeUrl.substring(userInfoEnd + 1);
            }
            authorityEnd = safeUrl.indexOf('/', authorityStart);
            if (authorityEnd >= 0) {
                safeUrl = safeUrl.substring(0, authorityEnd) + maskPath(safeUrl.substring(authorityEnd));
            }
        }
        return safeUrl.replaceAll("[\\p{Cntrl}]", "?");
    }

    private static String maskPath(String rawPath) {
        String[] segments = rawPath.split("/", -1);
        StringBuilder result = new StringBuilder(rawPath.length());
        for (int i = 0; i < segments.length; i++) {
            if (i > 0) {
                result.append('/');
            }
            String segment = segments[i];
            if (segment.isEmpty() || (segment.length() <= 20 && SAFE_PATH_SEGMENT.matcher(segment).matches())) {
                result.append(segment);
            } else {
                result.append("***");
            }
        }
        return result.toString();
    }
}
