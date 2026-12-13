package com.posterm.mobiledashboard.ui;

import android.os.Handler;
import android.os.Looper;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.posterm.mobiledashboard.model.Transaction;
import com.posterm.mobiledashboard.model.TransactionPage;
import com.posterm.mobiledashboard.repository.TransactionFilter;
import com.posterm.mobiledashboard.repository.TransactionRepository;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class TransactionListViewModel extends ViewModel {
    private static final long UPDATE_DELAY_MILLIS = 250;
    private static final long INITIAL_RECONNECT_DELAY_MILLIS = 1_000;
    private static final long MAX_RECONNECT_DELAY_MILLIS = 30_000;
    private static final long UPDATE_RETRY_DELAY_MILLIS = 5_000;

    private enum RequestKind {
        INITIAL, REFRESH, PAGING, LIVE_UPDATE
    }

    private enum Direction {
        NEXT, PREVIOUS
    }

    private final TransactionRepository repository;
    private final Scheduler scheduler;
    private final MutableLiveData<TransactionListState> state = new MutableLiveData<>();
    private final List<Transaction> transactions = new ArrayList<>();
    private final List<String> pageCursors = new ArrayList<>();

    private String nextCursor;
    private int currentPageIndex;
    private RequestKind activeRequest;
    private Direction pendingNavigation;
    private int requestGeneration;
    private Runnable retryRequest;
    private TransactionFilter currentFilter = TransactionFilter.empty();

    private boolean updatesActive;
    private int streamGeneration;
    private String lastEventId;
    private long reconnectDelayMillis = INITIAL_RECONNECT_DELAY_MILLIS;
    private Runnable cancelStream;
    private Runnable cancelReconnect;
    private Runnable cancelUpdate;
    private boolean updatePending;

    public TransactionListViewModel(TransactionRepository repository) {
        this(repository, TransactionListViewModel::scheduleOnMainThread);
    }

    TransactionListViewModel(TransactionRepository repository, Scheduler scheduler) {
        this.repository = repository;
        this.scheduler = scheduler;
        pageCursors.add(null);
        loadPage(null, 0, RequestKind.INITIAL);
    }

    public void startUpdates() {
        if (updatesActive) {
            return;
        }
        updatesActive = true;
        reconnectDelayMillis = INITIAL_RECONNECT_DELAY_MILLIS;
        openStream();
    }

    public void stopUpdates() {
        updatesActive = false;
        streamGeneration++;
        if (cancelStream != null) {
            cancelStream.run();
            cancelStream = null;
        }
        if (cancelReconnect != null) {
            cancelReconnect.run();
            cancelReconnect = null;
        }
        if (cancelUpdate != null) {
            cancelUpdate.run();
            cancelUpdate = null;
        }
        updatePending = false;
    }

    @Override
    protected void onCleared() {
        stopUpdates();
        requestGeneration++;
        pendingNavigation = null;
        super.onCleared();
    }

    private void openStream() {
        int generation = ++streamGeneration;
        cancelStream = repository.openUpdates(lastEventId, new TransactionRepository.UpdateListener() {
            @Override
            public void onOpen() {
                if (generation == streamGeneration) {
                    reconnectDelayMillis = INITIAL_RECONNECT_DELAY_MILLIS;
                    // A connection without a replay cursor starts at the journal tail.
                    onHistoryChanged(null);
                }
            }

            @Override
            public void onHistoryChanged(String eventId) {
                if (generation != streamGeneration) {
                    return;
                }
                if (eventId != null && !eventId.isEmpty()) {
                    lastEventId = eventId;
                }
                updatePending = true;
                scheduleUpdate(UPDATE_DELAY_MILLIS);
            }

            @Override
            public void onDisconnected() {
                if (generation != streamGeneration) {
                    return;
                }
                streamGeneration++;
                cancelStream = null;
                cancelReconnect = scheduler.schedule(() -> {
                    cancelReconnect = null;
                    openStream();
                }, reconnectDelayMillis);
                reconnectDelayMillis = Math.min(MAX_RECONNECT_DELAY_MILLIS, reconnectDelayMillis * 2);
            }
        });
    }

    private void scheduleUpdate(long delayMillis) {
        if (!updatesActive || !updatePending || activeRequest != null || cancelUpdate != null) {
            return;
        }
        cancelUpdate = scheduler.schedule(() -> {
            cancelUpdate = null;
            if (activeRequest == null) {
                updatePending = false;
                loadPage(pageCursors.get(currentPageIndex), currentPageIndex, RequestKind.LIVE_UPDATE);
            }
        }, delayMillis);
    }

    public LiveData<TransactionListState> getState() {
        return state;
    }

    public TransactionFilter getCurrentFilter() {
        return currentFilter;
    }

    public void applyFilter(TransactionFilter filter) {
        TransactionFilter safeFilter = filter == null ? TransactionFilter.empty() : filter;
        if (safeFilter.equals(currentFilter)) {
            return;
        }

        requestGeneration++;
        activeRequest = null;
        pendingNavigation = null;
        currentFilter = safeFilter;
        transactions.clear();
        nextCursor = null;
        currentPageIndex = 0;
        pageCursors.clear();
        pageCursors.add(null);
        loadPage(null, 0, RequestKind.INITIAL);
    }

    public void refresh() {
        loadPage(pageCursors.get(currentPageIndex), currentPageIndex, RequestKind.REFRESH);
    }

    public void retry() {
        if (retryRequest != null) {
            retryRequest.run();
        }
    }

    public void loadNextPage() {
        navigate(Direction.NEXT);
    }

    public void loadPreviousPage() {
        navigate(Direction.PREVIOUS);
    }

    private void navigate(Direction direction) {
        if (direction == Direction.NEXT ? nextCursor == null : currentPageIndex == 0) {
            return;
        }
        if (activeRequest != null) {
            if (activeRequest == RequestKind.LIVE_UPDATE && pendingNavigation == null) {
                pendingNavigation = direction;
            }
            return;
        }
        if (direction == Direction.NEXT) {
            loadPage(nextCursor, currentPageIndex + 1, RequestKind.PAGING);
        } else {
            int previousPageIndex = currentPageIndex - 1;
            loadPage(pageCursors.get(previousPageIndex), previousPageIndex, RequestKind.PAGING);
        }
    }

    private void loadPage(String cursor, int targetPageIndex, RequestKind kind) {
        if (activeRequest != null) {
            return;
        }

        activeRequest = kind;
        retryRequest = null;
        if (kind == RequestKind.PAGING && !transactions.isEmpty()) {
            publish(TransactionListState.Status.CONTENT, false, true, null);
        } else if (kind == RequestKind.REFRESH && !transactions.isEmpty()) {
            publish(TransactionListState.Status.CONTENT, true, false, null);
        } else if (kind != RequestKind.LIVE_UPDATE) {
            publish(TransactionListState.Status.LOADING, false, false, null);
        }

        requestPage(cursor, targetPageIndex, kind, requestGeneration);
    }

    private void requestPage(String cursor, int targetPageIndex, RequestKind kind, int generation) {
        repository.getTransactions(currentFilter, cursor, new TransactionRepository.Callback() {
            @Override
            public void onSuccess(TransactionPage page) {
                if (generation != requestGeneration) {
                    return;
                }
                List<Transaction> items = itemsOrEmpty(page);
                if (items.isEmpty() && targetPageIndex > 0) {
                    // This cursor no longer has matching rows. Keep the current view until
                    // we find the nearest usable page or confirm the entire result is empty.
                    int previousPageIndex = targetPageIndex - 1;
                    requestPage(pageCursors.get(previousPageIndex), previousPageIndex, kind, generation);
                    return;
                }

                boolean stayedOnPage = currentPageIndex == targetPageIndex;
                if (pageCursors.size() == targetPageIndex) {
                    pageCursors.add(cursor);
                } else {
                    pageCursors.set(targetPageIndex, cursor);
                    pageCursors.subList(targetPageIndex + 1, pageCursors.size()).clear();
                }
                transactions.clear();
                transactions.addAll(items);
                nextCursor = items.isEmpty() ? null : page.getNextCursor();
                currentPageIndex = targetPageIndex;
                publish(currentContentStatus(), false, false, null);
                finishRequest(stayedOnPage, UPDATE_DELAY_MILLIS);
            }

            @Override
            public void onError(Throwable error) {
                if (generation != requestGeneration) {
                    return;
                }
                retryRequest = () -> loadPage(cursor, targetPageIndex, kind);
                if (transactions.isEmpty()) {
                    nextCursor = null;
                    publish(TransactionListState.Status.ERROR, false, false, messageOf(error));
                } else {
                    publish(TransactionListState.Status.CONTENT, false, false, messageOf(error));
                }
                boolean liveUpdate = kind == RequestKind.LIVE_UPDATE;
                if (liveUpdate && updatesActive) {
                    updatePending = true;
                }
                finishRequest(targetPageIndex == currentPageIndex,
                        liveUpdate ? UPDATE_RETRY_DELAY_MILLIS : UPDATE_DELAY_MILLIS);
            }
        });
    }

    private void finishRequest(boolean allowNavigation, long updateDelayMillis) {
        activeRequest = null;
        Direction navigation = pendingNavigation;
        pendingNavigation = null;
        if (allowNavigation && navigation != null) {
            navigate(navigation);
        }
        scheduleUpdate(updateDelayMillis);
    }

    private List<Transaction> itemsOrEmpty(TransactionPage page) {
        if (page == null || page.getItems() == null) {
            return Collections.emptyList();
        }
        return page.getItems();
    }

    private TransactionListState.Status currentContentStatus() {
        return transactions.isEmpty()
                ? TransactionListState.Status.EMPTY
                : TransactionListState.Status.CONTENT;
    }

    private void publish(
            TransactionListState.Status status,
            boolean refreshing,
            boolean loadingMore,
            String errorMessage
    ) {
        state.setValue(new TransactionListState(
                status,
                transactions,
                refreshing,
                loadingMore,
                currentPageIndex > 0,
                nextCursor != null,
                currentPageIndex + 1,
                errorMessage
        ));
    }

    private String messageOf(Throwable error) {
        if (error == null || error.getMessage() == null || error.getMessage().trim().isEmpty()) {
            return "Unknown transaction loading error";
        }
        return error.getMessage();
    }

    private static Runnable scheduleOnMainThread(Runnable action, long delayMillis) {
        Handler handler = new Handler(Looper.getMainLooper());
        handler.postDelayed(action, delayMillis);
        return () -> handler.removeCallbacks(action);
    }

    interface Scheduler {
        Runnable schedule(Runnable action, long delayMillis);
    }
}
