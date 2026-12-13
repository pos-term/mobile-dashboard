package com.posterm.mobiledashboard.repository;

import com.posterm.mobiledashboard.model.TransactionPage;

public interface TransactionRepository {
    void getTransactions(TransactionFilter filter, String cursor, Callback callback);

    /** Opens the live history stream, with callbacks delivered on the main thread. */
    default Runnable openUpdates(String lastEventId, UpdateListener listener) {
        return () -> {};
    }

    interface UpdateListener {
        void onOpen();
        void onHistoryChanged(String eventId);
        void onDisconnected();
    }

    interface Callback {
        void onSuccess(TransactionPage page);

        void onError(Throwable error);
    }
}
