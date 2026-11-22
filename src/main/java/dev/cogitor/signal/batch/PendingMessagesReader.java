package dev.cogitor.signal.batch;

import dev.cogitor.signal.domain.MailMessage;
import dev.cogitor.signal.repository.MessageRepository;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.item.ItemStreamReader;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * Keyset-paginated reader over the {@code RECEIVED} queue.
 *
 * <p>Rows are selected by {@code id > lastId} instead of OFFSET paging: rows leave the window as soon as
 * the writer marks them {@code PROCESSED}, and SQLite is not supported by
 * {@code SqlPagingQueryProviderFactoryBean}. The position is stored in the step execution context so a
 * restarted job continues where the last committed chunk ended.
 */
public class PendingMessagesReader implements ItemStreamReader<MailMessage> {

    static final String KEY_LAST_ID = "pendingMessagesReader.lastId";

    private final MessageRepository messages;
    private final Long accountId;
    private final int pageSize;
    private final Deque<MailMessage> buffer = new ArrayDeque<>();

    private long lastId;
    private boolean exhausted;

    public PendingMessagesReader(MessageRepository messages, Long accountId, long sinceMessageId, int pageSize) {
        this.messages = messages;
        this.accountId = accountId;
        this.lastId = Math.max(0, sinceMessageId);
        this.pageSize = Math.max(1, pageSize);
    }

    @Override
    public MailMessage read() {
        while (buffer.isEmpty()) {
            if (exhausted) {
                return null;
            }
            List<MailMessage> page = messages.findReceivedAfter(accountId, lastId, pageSize);
            if (page.isEmpty()) {
                exhausted = true;
                return null;
            }
            buffer.addAll(page);
            if (page.size() < pageSize) {
                exhausted = true;
            }
        }
        MailMessage next = buffer.poll();
        lastId = Math.max(lastId, next.id());
        return next;
    }

    @Override
    public void open(ExecutionContext executionContext) {
        if (executionContext.containsKey(KEY_LAST_ID)) {
            lastId = Math.max(lastId, executionContext.getLong(KEY_LAST_ID));
        }
        buffer.clear();
        exhausted = false;
    }

    @Override
    public void update(ExecutionContext executionContext) {
        executionContext.putLong(KEY_LAST_ID, lastId);
    }

    @Override
    public void close() {
        buffer.clear();
    }
}
