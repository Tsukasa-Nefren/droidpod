package me.hyunseob.droidpod;

import java.util.HashMap;
import java.util.Map;

final class OperationLogTest {
    static void run() {
        OperationLog log = new OperationLog(3);

        Check.eq(OperationLog.FRESH, log.begin("alice", "op-1", "hello").state, "first use of an id goes ahead");
        Check.eq(OperationLog.IN_FLIGHT, log.begin("alice", "op-1", "hello").state, "a retry during the first call waits");
        log.finish("alice", "op-1", "hello", "{\"outcome\":\"sent\"}");
        OperationLog.Claim again = log.begin("alice", "op-1", "hello");
        Check.eq(OperationLog.DONE, again.state, "a retry after the first call is answered from the log");
        Check.eq("{\"outcome\":\"sent\"}", again.result, "with the first call's result");

        Check.eq(OperationLog.CONFLICT, log.begin("alice", "op-1", "goodbye").state,
                "the same id for another message is refused, not answered with the old result");
        Check.eq(OperationLog.DONE, log.begin("alice", "op-1", "hello").state, "the refusal leaves the entry alone");

        Check.eq(OperationLog.FRESH, log.begin("bob", "op-1", "hello").state,
                "another client's id is another operation, even for the same message");
        log.finish("bob", "op-1", "hello", null);
        Check.eq(OperationLog.FRESH, log.begin("bob", "op-1", "something else").state,
                "an attempt that delivered nothing frees its id");
        log.finish("bob", "op-1", "something else", "{}");

        // "1:a" + "bc" and "2:ab" + "c" must not meet.
        Check.eq(OperationLog.FRESH, log.begin("a", "bc", "p").state, "client a, id bc");
        Check.eq(OperationLog.FRESH, log.begin("ab", "c", "p").state, "client ab, id c");
        Check.eq(OperationLog.FRESH, log.begin("", "op-1", "hello").state, "an unknown caller is a caller of its own");

        // Capacity 3: alice's entry was the eldest and is gone by now.
        Check.eq(OperationLog.FRESH, log.begin("alice", "op-1", "goodbye").state, "old entries make room");

        afterARestart();
        withoutAWorkingStore();
    }

    /** What is on the disk; every log opened on it is another process. */
    private static final class Disk implements OperationLog.Store {
        final Map<String, String> saved = new HashMap<>();
        /** What had to be there before begin returned. */
        int atOnce;

        @Override public Map<String, String> load() {
            return new HashMap<>(saved);
        }

        @Override public void save(String key, String value, boolean now) {
            if (now) atOnce++;
            if (value == null) saved.remove(key);
            else saved.put(key, value);
        }

        OperationLog process(int max) {
            OperationLog log = new OperationLog(max);
            log.open(this);
            return log;
        }

        /** As if all of it had been saved by then. */
        void age(long ms) {
            for (Map.Entry<String, String> e : saved.entrySet()) {
                String[] v = e.getValue().split(" ", 2);
                e.setValue(Long.parseLong(v[0]) - ms + " " + v[1]);
            }
        }
    }

    private static void afterARestart() {
        Disk disk = new Disk();
        OperationLog first = disk.process(3);
        Check.eq(OperationLog.FRESH, first.begin("alice", "cut", "hello there").state, "nothing is saved yet");
        Check.eq(1, disk.atOnce, "saved before the caller goes ahead");
        Check.eq(OperationLog.IN_FLIGHT, first.begin("alice", "cut", "hello there").state, "it still runs in this process");
        first.begin("alice", "done", "hello there");
        first.finish("alice", "done", "hello there", "{\"outcome\":\"sent\",\"title\":\"Ann Lee\"}", "{\"outcome\":\"sent\"}");
        first.begin("alice", "refused", "hello there");
        first.finish("alice", "refused", "hello there", null);
        Check.eq("{\"outcome\":\"sent\",\"title\":\"Ann Lee\"}", first.result("alice", "done"), "all of it while the process lives");
        for (String secret : new String[] {"alice", "cut", "done", "hello", "Ann"}) {
            Check.eq(false, disk.saved.toString().contains(secret), secret + " is not on the disk");
        }

        first.begin("alice", "broken", "hello there");
        first.lose("alice", "broken", "hello there");
        Check.eq(OperationLog.LOST, first.begin("alice", "broken", "hello there").state, "it broke off, and nobody knows what it did");
        Check.eq(OperationLog.CONFLICT, first.begin("alice", "broken", "goodbye").state, "for another request as well");
        Check.eq(OperationLog.LOST, disk.process(4).begin("alice", "broken", "hello there").state, "also after a restart");
        first.finish("alice", "broken", "hello there", null);

        OperationLog next = disk.process(3);
        next.open(new Disk());
        Check.eq(OperationLog.CONFLICT, next.begin("alice", "cut", "goodbye").state, "another request, whatever became of the first");
        Check.eq(OperationLog.LOST, next.begin("alice", "cut", "hello there").state, "nobody knows what became of it");
        Check.eq(OperationLog.LOST, next.begin("alice", "cut", "hello there").state, "and asking again changes nothing");
        Check.eq(OperationLog.DONE, next.begin("alice", "done", "hello there").state, "a finished one is answered from the disk");
        Check.eq("{\"outcome\":\"sent\"}", next.result("alice", "done"), "with what was saved of its result");
        Check.eq(OperationLog.FRESH, next.begin("bob", "cut", "hello there").state, "another client's id is still another one");
        next.finish("bob", "cut", "hello there", null);
        Check.eq(OperationLog.FRESH, next.begin("alice", "refused", "hello there").state, "what sent nothing may try again");

        // Capacity 3: the eldest makes room on the disk as well.
        next.begin("alice", "fourth", "hello there");
        Check.eq(3, disk.saved.size(), "no more on the disk than in the log");
        Check.eq(OperationLog.FRESH, disk.process(3).begin("alice", "cut", "hello there").state, "the eldest is forgotten");

        disk.age(OperationLog.KEPT_MS + 60_000);
        Check.eq(OperationLog.FRESH, disk.process(3).begin("alice", "done", "hello there").state, "a day later the id is free");
        Check.eq(1, disk.saved.size(), "and the old ones are off the disk");
        disk.age(60_000 - OperationLog.KEPT_MS);
        Check.eq(OperationLog.LOST, disk.process(3).begin("alice", "done", "hello there").state, "the clock was set back a little less than a day");

        disk.saved.clear();
        disk.saved.put("x", "");
        disk.saved.put("y", "nonsense");
        disk.saved.put("z", "12");
        Check.eq(OperationLog.FRESH, disk.process(3).begin("alice", "done", "hello there").state, "what cannot be read is no entry");
        Check.eq(1, disk.saved.size(), "and does not stay");
    }

    private static void withoutAWorkingStore() {
        OperationLog log = new OperationLog(3);
        log.open(new OperationLog.Store() {
            @Override public Map<String, String> load() {
                throw new IllegalStateException("locked");
            }

            @Override public void save(String key, String value, boolean now) {
                throw new IllegalStateException("full");
            }
        });
        Check.eq(OperationLog.FRESH, log.begin("alice", "op-1", "hello").state, "a disk that fails holds nothing up");
        log.finish("alice", "op-1", "hello", "{}");
        Check.eq(OperationLog.DONE, log.begin("alice", "op-1", "hello").state, "and the process still knows");
    }
}
