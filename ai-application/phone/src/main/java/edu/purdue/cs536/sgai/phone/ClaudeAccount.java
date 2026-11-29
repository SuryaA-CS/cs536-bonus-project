package edu.purdue.cs536.sgai.phone;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.errors.NotFoundException;
import com.anthropic.errors.PermissionDeniedException;
import com.anthropic.errors.RateLimitException;
import com.anthropic.errors.UnauthorizedException;
import com.anthropic.models.models.ModelInfo;

/**
 * Connects to the Claude API with the app's built-in Anthropic API key and owns the SDK client
 * that later sessions will use.
 *
 * <p>Connecting = asking the Models API about the model chosen for new sessions. That one call
 * (no tokens billed) proves the key is valid <em>and</em> that the account can use that model.
 *
 * <p>Two models can be chosen (BONUS-PartD, to compare their latency): {@link #OPUS} and
 * {@link #SONNET}. Each session keeps the model it was started with.
 */
final class ClaudeAccount {
    static final String OPUS = "claude-opus-5-5";
    static final String SONNET = "claude-sonnet-5-5";
    /** The default, and the model of sessions saved before the choice existed. */
    static final String MODEL = OPUS;

    /** One of the selectable models (anything else falls back to {@link #MODEL}). */
    static String normalize(String model) {
        return SONNET.equals(model) ? SONNET : OPUS;
    }

    /** "Opus 5.5" / "Sonnet 5.5". */
    static String shortName(String model) {
        return SONNET.equals(normalize(model)) ? "Sonnet 5.5" : "Opus 5.5";
    }

    /** Outcome of a connection attempt. */
    static final class Result {
        final boolean ok;
        /** True if the key itself was rejected (retrying won't help; the key must be replaced). */
        final boolean keyRejected;
        final String message;

        private Result(boolean ok, boolean keyRejected, String message) {
            this.ok = ok;
            this.keyRejected = keyRejected;
            this.message = message;
        }
    }

    private AnthropicClient client;
    private String modelName = MODEL;

    /** Blocking network call; run it off the UI thread. {@code model}: the one new sessions use. */
    synchronized Result connect(String apiKey, String model) {
        String id = normalize(model);
        AnthropicClient candidate = AnthropicOkHttpClient.builder().apiKey(apiKey).build();
        try {
            ModelInfo info = candidate.models().retrieve(id);
            disconnect();
            client = candidate;
            modelName = info.displayName();
            return new Result(true, false, "Connected");
        } catch (UnauthorizedException e) {
            candidate.close();
            return new Result(false, true, "The built-in API key was rejected. "
                    + "Put a valid key in ai-application/local.properties (anthropic.apiKey) and rebuild.");
        } catch (PermissionDeniedException e) {
            candidate.close();
            return new Result(false, true, "This key isn't allowed to use " + id + ".");
        } catch (NotFoundException e) {
            candidate.close();
            return new Result(false, true, id + " isn't available to this account.");
        } catch (RateLimitException e) {
            candidate.close();
            return new Result(false, false, "Anthropic is rate-limiting this key. Try again in a minute.");
        } catch (AnthropicServiceException e) {
            candidate.close();
            return new Result(false, false, "Anthropic API error (HTTP " + e.statusCode() + "). Try again.");
        } catch (AnthropicIoException e) {
            candidate.close();
            return new Result(false, false, "Couldn't reach Anthropic. Check the phone's internet connection.");
        }
    }

    synchronized void disconnect() {
        if (client != null) client.close();
        client = null;
    }

    synchronized boolean isConnected() {
        return client != null;
    }

    /** The SDK client for the connected key, or null if not connected. */
    synchronized AnthropicClient client() {
        return client;
    }

    /** Display name of the model sessions will use, e.g. "Claude Opus 5.5". */
    synchronized String modelName() {
        return modelName;
    }

    /** "sk-ant-…wxyz": enough to recognise a key without revealing it. */
    static String mask(String apiKey) {
        if (apiKey == null || apiKey.length() < 12) return "(hidden)";
        return apiKey.substring(0, 7) + "…" + apiKey.substring(apiKey.length() - 4);
    }
}
