package com.posterm.mobiledashboard.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;

import com.google.gson.Gson;
import com.posterm.mobiledashboard.model.TransactionPage;
import com.posterm.mobiledashboard.model.TransactionStatus;
import com.posterm.mobiledashboard.repository.TransactionFilter;
import com.posterm.mobiledashboard.repository.TransactionRepository;

import org.junit.Rule;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;

public final class TransactionListViewModelTest {
    @Rule
    public final InstantTaskExecutorRule instantTaskExecutorRule = new InstantTaskExecutorRule();

    @Test
    public void loadShowsLoadingThenContent() {
        FakeRepository repository = new FakeRepository(false);
        TransactionListViewModel viewModel = new TransactionListViewModel(repository);

        assertEquals(TransactionListState.Status.LOADING, stateOf(viewModel).getStatus());

        repository.succeed(page("tx-1", null));

        TransactionListState state = stateOf(viewModel);
        assertEquals(TransactionListState.Status.CONTENT, state.getStatus());
        assertEquals(1, state.getTransactions().size());
    }

    @Test
    public void emptyPageShowsEmptyState() {
        FakeRepository repository = new FakeRepository(true);
        repository.enqueueSuccess(emptyPage());

        TransactionListViewModel viewModel = new TransactionListViewModel(repository);

        assertEquals(TransactionListState.Status.EMPTY, stateOf(viewModel).getStatus());
        assertTrue(stateOf(viewModel).getTransactions().isEmpty());
    }

    @Test
    public void failureShowsErrorState() {
        FakeRepository repository = new FakeRepository(true);
        repository.enqueueError(new IOException("offline"));

        TransactionListViewModel viewModel = new TransactionListViewModel(repository);

        assertEquals(TransactionListState.Status.ERROR, stateOf(viewModel).getStatus());
        assertEquals("offline", stateOf(viewModel).getErrorMessage());
    }

    @Test
    public void retryLoadsContentAfterFailure() {
        FakeRepository repository = new FakeRepository(true);
        repository.enqueueError(new IOException("temporary"));
        repository.enqueueSuccess(page("tx-retry", null));
        TransactionListViewModel viewModel = new TransactionListViewModel(repository);

        viewModel.retry();

        assertEquals(TransactionListState.Status.CONTENT, stateOf(viewModel).getStatus());
        assertEquals("tx-retry", stateOf(viewModel).getTransactions().get(0).getTransactionId());
        assertEquals(2, repository.cursors.size());
    }

    @Test
    public void nextPageReplacesContentAndUsesCursor() {
        FakeRepository repository = new FakeRepository(true);
        repository.enqueueSuccess(page("tx-1", "cursor-2"));
        repository.enqueueSuccess(page("tx-2", null));
        TransactionListViewModel viewModel = new TransactionListViewModel(repository);

        assertTrue(stateOf(viewModel).hasMore());
        viewModel.loadNextPage();

        TransactionListState state = stateOf(viewModel);
        assertEquals(Arrays.asList(null, "cursor-2"), repository.cursors);
        assertEquals(1, state.getTransactions().size());
        assertEquals("tx-2", state.getTransactions().get(0).getTransactionId());
        assertEquals(2, state.getPageNumber());
        assertTrue(state.hasPrevious());
        assertFalse(state.hasMore());
        assertFalse(state.isLoadingMore());
    }

    @Test
    public void retryAfterPagingFailureUsesTheFailedCursor() {
        FakeRepository repository = new FakeRepository(true);
        repository.enqueueSuccess(page("tx-1", "cursor-2"));
        repository.enqueueError(new IOException("offline"));
        repository.enqueueSuccess(page("tx-2", null));
        TransactionListViewModel viewModel = new TransactionListViewModel(repository);

        viewModel.loadNextPage();
        assertEquals("tx-1", stateOf(viewModel).getTransactions().get(0).getTransactionId());
        assertEquals("offline", stateOf(viewModel).getErrorMessage());

        viewModel.retry();
        assertEquals(Arrays.asList(null, "cursor-2", "cursor-2"), repository.cursors);
        assertEquals(2, stateOf(viewModel).getPageNumber());
        assertEquals("tx-2", stateOf(viewModel).getTransactions().get(0).getTransactionId());
    }

    @Test
    public void previousPageUsesRememberedCursor() {
        FakeRepository repository = new FakeRepository(true);
        repository.enqueueSuccess(page("tx-1", "cursor-2"));
        repository.enqueueSuccess(page("tx-2", null));
        repository.enqueueSuccess(page("tx-1", "cursor-2"));
        TransactionListViewModel viewModel = new TransactionListViewModel(repository);

        viewModel.loadNextPage();
        viewModel.loadPreviousPage();

        TransactionListState state = stateOf(viewModel);
        assertEquals(Arrays.asList(null, "cursor-2", null), repository.cursors);
        assertEquals("tx-1", state.getTransactions().get(0).getTransactionId());
        assertEquals(1, state.getPageNumber());
        assertFalse(state.hasPrevious());
        assertTrue(state.hasMore());
    }

    @Test
    public void applyingFilterReloadsFirstPageWithSelectedValues() {
        FakeRepository repository = new FakeRepository(true);
        repository.enqueueSuccess(page("tx-all", "cursor-old"));
        repository.enqueueSuccess(page("tx-filtered", null));
        TransactionListViewModel viewModel = new TransactionListViewModel(repository);
        TransactionFilter filter = new TransactionFilter(
                "TERM-02",
                TransactionStatus.FAILED,
                "2026-10-24T00:00:00.000Z",
                "2026-10-26T00:00:00.000Z"
        );

        viewModel.applyFilter(filter);

        assertEquals(filter, viewModel.getCurrentFilter());
        assertEquals(filter, repository.filters.get(1));
        assertEquals(Arrays.asList(null, null), repository.cursors);
        assertEquals(1, stateOf(viewModel).getTransactions().size());
        assertEquals("tx-filtered", stateOf(viewModel).getTransactions().get(0).getTransactionId());
        assertEquals(1, stateOf(viewModel).getPageNumber());
        assertFalse(stateOf(viewModel).hasPrevious());
    }

    @Test
    public void liveEventsReloadActiveFilterAfterPendingBecomesFinal() {
        FakeRepository repository = new FakeRepository(false);
        FakeScheduler scheduler = new FakeScheduler();
        TransactionListViewModel viewModel = new TransactionListViewModel(repository, scheduler);
        TransactionFilter filter = new TransactionFilter(null, TransactionStatus.PENDING, null, null);
        repository.succeed(emptyPage());
        viewModel.applyFilter(filter);
        repository.succeed(emptyPage());
        viewModel.startUpdates();
        repository.listener.onOpen();
        repository.listener.onHistoryChanged("journal/1-0");
        repository.listener.onHistoryChanged("journal/2-0");
        assertEquals(1, scheduler.tasks.size());

        scheduler.runNext(250);
        assertEquals(filter, repository.filters.get(2));
        repository.succeed(page("tx-pending", null, "pending"));
        assertEquals(TransactionStatus.PENDING,
                stateOf(viewModel).getTransactions().get(0).getStatus());

        repository.listener.onHistoryChanged("journal/3-0");
        scheduler.runNext(250);
        assertEquals(filter, repository.filters.get(3));
        repository.succeed(emptyPage());
        assertEquals(TransactionListState.Status.EMPTY, stateOf(viewModel).getStatus());
    }

    @Test
    public void liveEventDuringRestRefreshReloadsFinalStatusWithoutAddingADuplicate() {
        FakeRepository repository = new FakeRepository(false);
        FakeScheduler scheduler = new FakeScheduler();
        TransactionListViewModel viewModel = new TransactionListViewModel(repository, scheduler);
        viewModel.startUpdates();
        repository.listener.onOpen();
        repository.succeed(emptyPage());
        scheduler.runNext(250);

        repository.listener.onHistoryChanged("journal/1-0");
        assertTrue(scheduler.tasks.isEmpty());
        repository.succeed(page("tx-live", null, "pending"));
        assertEquals(TransactionStatus.PENDING,
                stateOf(viewModel).getTransactions().get(0).getStatus());

        scheduler.runNext(250);
        repository.succeed(page("tx-live", null, "failed"));
        assertEquals(1, stateOf(viewModel).getTransactions().size());
        assertEquals(TransactionStatus.FAILED,
                stateOf(viewModel).getTransactions().get(0).getStatus());
    }

    @Test
    public void updatesDuringPagingCoalesceAndRefreshTheNewPageAtItsCursor() {
        FakeRepository repository = new FakeRepository(false);
        FakeScheduler scheduler = new FakeScheduler();
        TransactionListViewModel viewModel = new TransactionListViewModel(repository, scheduler);
        repository.succeed(page("tx-page-1", "cursor-2"));
        viewModel.startUpdates();
        repository.listener.onOpen();
        viewModel.loadNextPage();
        repository.listener.onHistoryChanged("journal/1-0");
        scheduler.runNext(250);
        repository.listener.onHistoryChanged("journal/2-0");
        assertEquals(2, repository.cursors.size());
        assertTrue(scheduler.tasks.isEmpty());

        repository.succeed(page("tx-page-2", "cursor-3"));
        scheduler.runNext(250);
        assertEquals(Arrays.asList(null, "cursor-2", "cursor-2"), repository.cursors);
        repository.succeed(emptyPage());
        assertEquals(2, stateOf(viewModel).getPageNumber());
        assertTrue(stateOf(viewModel).hasPrevious());
        assertFalse(stateOf(viewModel).hasMore());
    }

    @Test
    public void reconnectResumesFromLastEventAndResyncReplacesThePage() {
        FakeRepository repository = new FakeRepository(false);
        FakeScheduler scheduler = new FakeScheduler();
        TransactionListViewModel viewModel = new TransactionListViewModel(repository, scheduler);
        repository.succeed(emptyPage());
        viewModel.startUpdates();
        repository.listener.onHistoryChanged("journal/1-0");
        scheduler.runNext(250);
        repository.succeed(page("tx-before", null));
        repository.listener.onDisconnected();
        assertEquals(1, repository.streamCursors.size());

        scheduler.runNext(1_000);
        assertEquals(Arrays.asList(null, "journal/1-0"), repository.streamCursors);
        repository.listener.onOpen();
        repository.listener.onHistoryChanged("new-journal/3-0"); // resync with replacement cursor
        repository.listener.onHistoryChanged("new-journal/4-0");
        scheduler.runNext(250);
        repository.succeed(page("tx-replayed", null));
        assertEquals(1, stateOf(viewModel).getTransactions().size());
        assertEquals("tx-replayed", stateOf(viewModel).getTransactions().get(0).getTransactionId());

        repository.listener.onHistoryChanged(null); // resync while the journal is unavailable
        scheduler.runNext(250);
        repository.succeed(page("tx-replayed", null));
        repository.listener.onDisconnected();
        scheduler.runNext(1_000);
        assertEquals("new-journal/4-0", repository.streamCursors.get(2));
    }

    @Test
    public void leavingScreenCancelsUpdatesAndIgnoresOldCallbacksOnReturn() {
        FakeRepository repository = new FakeRepository(false);
        FakeScheduler scheduler = new FakeScheduler();
        TransactionListViewModel viewModel = new TransactionListViewModel(repository, scheduler);
        repository.succeed(emptyPage());
        viewModel.startUpdates();
        viewModel.startUpdates();
        assertEquals(1, repository.streamCursors.size());
        TransactionRepository.UpdateListener oldListener = repository.listener;
        oldListener.onHistoryChanged("journal/1-0");
        viewModel.stopUpdates();
        assertEquals(1, repository.streamCancellations);
        assertTrue(scheduler.tasks.isEmpty());

        viewModel.startUpdates();
        assertEquals(Arrays.asList(null, "journal/1-0"), repository.streamCursors);
        oldListener.onHistoryChanged("journal/2-0");
        oldListener.onDisconnected();
        assertTrue(scheduler.tasks.isEmpty());
        repository.listener.onDisconnected();
        viewModel.stopUpdates();
        assertTrue(scheduler.tasks.isEmpty());
    }

    @Test
    public void liveRefreshRetriesRestFailureEvenWithoutAnotherEvent() {
        FakeRepository repository = new FakeRepository(true);
        FakeScheduler scheduler = new FakeScheduler();
        repository.enqueueSuccess(page("tx-initial", null));
        repository.enqueueError(new IOException("temporary"));
        repository.enqueueSuccess(page("tx-after-retry", null));
        TransactionListViewModel viewModel = new TransactionListViewModel(repository, scheduler);
        viewModel.startUpdates();
        repository.listener.onHistoryChanged("journal/1-0");
        scheduler.runNext(250);
        assertEquals("tx-initial", stateOf(viewModel).getTransactions().get(0).getTransactionId());
        scheduler.runNext(5_000);
        assertEquals("tx-after-retry", stateOf(viewModel).getTransactions().get(0).getTransactionId());
    }

    private TransactionListState stateOf(TransactionListViewModel viewModel) {
        TransactionListState state = viewModel.getState().getValue();
        assertNotNull(state);
        return state;
    }

    private TransactionPage emptyPage() {
        return new Gson().fromJson("{\"items\":[],\"next_cursor\":null}", TransactionPage.class);
    }

    private TransactionPage page(String id, String nextCursor) {
        return page(id, nextCursor, "success");
    }

    private TransactionPage page(String id, String nextCursor, String status) {
        String cursorJson = nextCursor == null ? "null" : "\"" + nextCursor + "\"";
        String json = "{\"items\":[{"
                + "\"transaction_id\":\"" + id + "\","
                + "\"terminal_id\":\"TERM-01\","
                + "\"amount_minor\":1250,"
                + "\"currency\":\"RUB\","
                + "\"status\":\"" + status + "\","
                + "\"created_at\":\"2026-10-25T08:00:00.000Z\""
                + "}],\"next_cursor\":" + cursorJson + "}";
        return new Gson().fromJson(json, TransactionPage.class);
    }

    private static final class FakeRepository implements TransactionRepository {
        private final boolean autoDispatch;
        private final Deque<Result> results = new ArrayDeque<>();
        private final List<String> cursors = new ArrayList<>();
        private final List<TransactionFilter> filters = new ArrayList<>();
        private final List<String> streamCursors = new ArrayList<>();
        private Callback pendingCallback;
        private UpdateListener listener;
        private int streamCancellations;

        FakeRepository(boolean autoDispatch) {
            this.autoDispatch = autoDispatch;
        }

        void enqueueSuccess(TransactionPage page) {
            results.addLast(Result.success(page));
        }

        void enqueueError(Throwable error) {
            results.addLast(Result.error(error));
        }

        void succeed(TransactionPage page) {
            assertNotNull(pendingCallback);
            Callback callback = pendingCallback;
            pendingCallback = null;
            callback.onSuccess(page);
        }

        @Override
        public Runnable openUpdates(String lastEventId, UpdateListener listener) {
            streamCursors.add(lastEventId);
            this.listener = listener;
            return () -> streamCancellations++;
        }

        @Override
        public void getTransactions(TransactionFilter filter, String cursor, Callback callback) {
            filters.add(filter);
            cursors.add(cursor);
            if (!autoDispatch) {
                assertNull(pendingCallback);
                pendingCallback = callback;
                return;
            }

            Result result = results.removeFirst();
            if (result.error != null) {
                callback.onError(result.error);
            } else {
                callback.onSuccess(result.page);
            }
        }
    }

    private static final class FakeScheduler implements TransactionListViewModel.Scheduler {
        private final Deque<ScheduledTask> tasks = new ArrayDeque<>();

        @Override
        public Runnable schedule(Runnable action, long delayMillis) {
            ScheduledTask task = new ScheduledTask(action, delayMillis);
            tasks.addLast(task);
            return () -> tasks.remove(task);
        }

        void runNext(long expectedDelayMillis) {
            ScheduledTask task = tasks.removeFirst();
            assertEquals(expectedDelayMillis, task.delayMillis);
            task.action.run();
        }
    }

    private static final class ScheduledTask {
        private final Runnable action;
        private final long delayMillis;

        ScheduledTask(Runnable action, long delayMillis) {
            this.action = action;
            this.delayMillis = delayMillis;
        }
    }

    private static final class Result {
        private final TransactionPage page;
        private final Throwable error;

        private Result(TransactionPage page, Throwable error) {
            this.page = page;
            this.error = error;
        }

        static Result success(TransactionPage page) {
            return new Result(page, null);
        }

        static Result error(Throwable error) {
            return new Result(null, error);
        }
    }
}
