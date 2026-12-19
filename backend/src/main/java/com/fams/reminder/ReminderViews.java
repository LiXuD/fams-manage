package com.fams.reminder;

import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Typed wire shapes of the reminder domain, mirroring contracts/fams-core-v1.yaml.
 * The message-centre rows follow the frozen pre-JAVA-11b MessageService.item projection
 * (identifiers stringified with an empty string for absent values, instants as ISO text);
 * the duty, anomaly, follow-up and subscription responses were already typed records before
 * this batch and stay where they are. No conditional keys exist on these three shapes:
 * every entry of the previous Map.of/Map.ofEntries assembly is always present.
 */
public final class ReminderViews {
    private ReminderViews() {
    }

    /** One inbox or exception row; TODO, REMINDER and RESULT branches share this exact key set by SQL UNION. */
    public record MessageItem(
            String kind,
            String id,
            String businessType,
            String businessId,
            String parentBusinessId,
            String parentBusinessType,
            String stage,
            String objectStage,
            String poolType,
            String assigneeAccountId,
            String openedAt,
            String deadlineAt,
            boolean read) {
    }

    public record MessagePage(List<MessageItem> items, long total, long unread, int page, int pageSize, String view) {
        public MessagePage {
            items = items == null ? null : List.copyOf(items);
        }
    }

    /** Personal read receipt acknowledgement; the id stays the stringified message id. */
    public record MessageReadReceipt(String kind, String id, boolean read) {
    }

    static MessageItem messageItem(MessageReadRepository.MessageRow row, Set<String> read) {
        return messageItem(row, read, true);
    }

    static MessageItem messageItem(MessageReadRepository.MessageRow row, Set<String> read, boolean extended) {
        String parent = Objects.toString(row.parentBusinessType(), "");
        return new MessageItem(row.messageKind(), Long.toString(row.id()), row.businessType(),
                Long.toString(row.businessId()), Objects.toString(row.parentBusinessId(), ""),
                !extended && "TRANSFER".equals(parent) ? "" : parent, row.stage(), row.objectStage(), row.poolType(),
                Objects.toString(row.assigneeAccountId(), ""), row.moment().toInstant(ZoneOffset.UTC).toString(),
                row.deadlineAt() == null ? "" : row.deadlineAt().toInstant(ZoneOffset.UTC).toString(),
                read.contains(row.messageKind() + ":" + row.id()));
    }
}
