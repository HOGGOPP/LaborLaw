package com.laborlaw.ragkbdemo.rag.generation;

import com.laborlaw.ragkbdemo.agent.api.RequestBudget;

import java.io.IOException;
import java.net.ProtocolException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** One retry loop for both model endpoints. A stage owns its builder, including its request ID. */
public final class GenerationBudgetPolicy {
    // A sub-millisecond timeout can round down to zero in the HTTP transport.
    private static final Duration MIN_CALL_TIME = Duration.ofMillis(1);

    private GenerationBudgetPolicy() {
    }

    public static Duration effectiveTimeout(RequestBudget budget, Duration configuredTimeout)
            throws HttpTimeoutException {
        Duration timeout = budget.cap(configuredTimeout);
        if (timeout.compareTo(MIN_CALL_TIME) < 0) {
            throw new HttpTimeoutException("insufficient request budget for model call");
        }
        return timeout;
    }

    /** Each delay permits one retry. Only send repeatable bodies, and parse after the loop. */
    public static HttpResponse<String> send(HttpClient client, HttpRequest.Builder request,
                                            RequestBudget budget, Duration configuredTimeout,
                                            long... backoffMillis) throws IOException, InterruptedException {
        for (int attempt = 0; ; attempt++) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException();
            }
            // Check again after serialization and every sleep. Budget timeouts are never retried.
            HttpRequest current = request.timeout(effectiveTimeout(budget, configuredTimeout)).build();
            try {
                HttpResponse<String> response = client.send(current,
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (attempt == backoffMillis.length || !isTransientStatus(response.statusCode())) {
                    return response;
                }
            } catch (ProtocolException ex) {
                throw ex;
            } catch (IOException ex) {
                if (attempt == backoffMillis.length) {
                    throw ex;
                }
            }

            long delay = backoffMillis[attempt];
            if (budget.remaining().compareTo(Duration.ofMillis(delay).plus(MIN_CALL_TIME)) < 0) {
                throw new HttpTimeoutException("insufficient request budget for model retry");
            }
            Thread.sleep(delay);
        }
    }

    static boolean isTransientStatus(int status) {
        return status == 408 || status == 429 || (status >= 500 && status < 600);
    }
}
