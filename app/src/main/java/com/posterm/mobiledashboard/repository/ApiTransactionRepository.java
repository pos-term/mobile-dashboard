package com.posterm.mobiledashboard.repository;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.posterm.mobiledashboard.model.TransactionPage;
import com.posterm.mobiledashboard.network.PaymentProcessorApi;
import com.posterm.mobiledashboard.network.PaymentProcessorClient;

import java.io.IOException;

import okhttp3.sse.EventSource;
import okhttp3.sse.EventSourceListener;
import retrofit2.Call;
import retrofit2.Response;

public final class ApiTransactionRepository implements TransactionRepository {
    private static final int PAGE_SIZE = 20;

    private final PaymentProcessorClient client;
    private final PaymentProcessorApi api;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public ApiTransactionRepository(PaymentProcessorClient client) {
        this.client = client;
        api = client.getApi();
    }

    @Override
    public Runnable openUpdates(String lastEventId, UpdateListener listener) {
        // A final status can remove a transaction from the active REST filter.
        EventSource source = client.openTransactionStream(lastEventId, new EventSourceListener() {
            @Override
            public void onOpen(@NonNull EventSource source, @NonNull okhttp3.Response response) {
                mainHandler.post(listener::onOpen);
            }

            @Override
            public void onEvent(
                    @NonNull EventSource source, @Nullable String id, @Nullable String type,
                    @NonNull String data
            ) {
                if ("transaction.updated".equals(type) || "resync".equals(type)) {
                    mainHandler.post(() -> listener.onHistoryChanged(id));
                }
            }

            @Override
            public void onClosed(@NonNull EventSource source) {
                mainHandler.post(listener::onDisconnected);
            }

            @Override
            public void onFailure(
                    @NonNull EventSource source, @Nullable Throwable error,
                    @Nullable okhttp3.Response response
            ) {
                mainHandler.post(listener::onDisconnected);
            }
        });
        return source::cancel;
    }

    @Override
    public void getTransactions(TransactionFilter filter, String cursor, Callback callback) {
        TransactionFilter safeFilter = filter == null ? TransactionFilter.empty() : filter;
        api.listTransactions(
                        safeFilter.getTerminalId(),
                        safeFilter.getStatuses(),
                        safeFilter.getTransactionIdPrefix(),
                        safeFilter.getMinAmountMinor(),
                        safeFilter.getMaxAmountMinor(),
                        safeFilter.getCurrency(),
                        safeFilter.getReason(),
                        safeFilter.getFromInclusive(),
                        safeFilter.getToExclusive(),
                        PAGE_SIZE,
                        cursor
                )
                .enqueue(new retrofit2.Callback<TransactionPage>() {
                    @Override
                    public void onResponse(
                            @NonNull Call<TransactionPage> call,
                            @NonNull Response<TransactionPage> response
                    ) {
                        TransactionPage page = response.body();
                        if (response.isSuccessful() && page != null) {
                            callback.onSuccess(page);
                            return;
                        }
                        callback.onError(new IOException(
                                "Transaction request failed with HTTP " + response.code()
                        ));
                    }

                    @Override
                    public void onFailure(@NonNull Call<TransactionPage> call, @NonNull Throwable error) {
                        callback.onError(error);
                    }
                });
    }
}
