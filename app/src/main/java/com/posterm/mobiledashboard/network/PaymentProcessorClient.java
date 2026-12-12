package com.posterm.mobiledashboard.network;

import com.posterm.mobiledashboard.model.ProblemDetails;

import java.io.IOException;
import java.lang.annotation.Annotation;
import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.ResponseBody;
import okhttp3.logging.HttpLoggingInterceptor;
import okhttp3.sse.EventSource;
import okhttp3.sse.EventSourceListener;
import okhttp3.sse.EventSources;
import retrofit2.Converter;
import retrofit2.Response;
import retrofit2.Retrofit;
import retrofit2.converter.gson.GsonConverterFactory;

public final class PaymentProcessorClient {
    private static final long STREAM_READ_TIMEOUT_SECONDS = 45;
    private final PaymentProcessorApi api;
    private final Converter<ResponseBody, ProblemDetails> problemConverter;
    private final HttpUrl streamUrl;
    private final EventSource.Factory eventSources;

    private PaymentProcessorClient(Retrofit retrofit, OkHttpClient httpClient) {
        api = retrofit.create(PaymentProcessorApi.class);
        problemConverter = retrofit.responseBodyConverter(
                ProblemDetails.class,
                new Annotation[0]
        );
        streamUrl = retrofit.baseUrl().newBuilder()
                .addPathSegments("v1/transactions/stream")
                .build();
        eventSources = EventSources.createFactory(httpClient.newBuilder()
                .readTimeout(STREAM_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .build());
    }

    public static PaymentProcessorClient create(ApiConfiguration configuration) {
        HttpLoggingInterceptor loggingInterceptor = new HttpLoggingInterceptor();
        loggingInterceptor.redactHeader("Authorization");
        loggingInterceptor.setLevel(configuration.isNetworkLoggingEnabled()
                ? HttpLoggingInterceptor.Level.BASIC
                : HttpLoggingInterceptor.Level.NONE);

        OkHttpClient httpClient = new OkHttpClient.Builder()
                .addInterceptor(new BearerTokenInterceptor(configuration.getBearerToken()))
                .addInterceptor(loggingInterceptor)
                .build();

        Retrofit retrofit = new Retrofit.Builder()
                .baseUrl(configuration.getBaseUrl())
                .client(httpClient)
                .addConverterFactory(GsonConverterFactory.create())
                .build();

        return new PaymentProcessorClient(retrofit, httpClient);
    }

    public PaymentProcessorApi getApi() {
        return api;
    }

    public EventSource openTransactionStream(String lastEventId, EventSourceListener listener) {
        Request.Builder request = new Request.Builder()
                .url(streamUrl)
                .header("Accept", "text/event-stream");
        if (lastEventId != null && !lastEventId.isEmpty()) {
            request.header("Last-Event-ID", lastEventId);
        }
        return eventSources.newEventSource(request.build(), listener);
    }

    public ProblemDetails parseError(Response<?> response) throws IOException {
        if (response.isSuccessful() || response.errorBody() == null) {
            return null;
        }
        return problemConverter.convert(response.errorBody());
    }
}
