package hk.citypulse.rawstore.internal.timeline;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * 随机到达顺序下验证不变式 I1 / I2（D03 §4.1、§4.3）。
 * 用一个内存模型执行 {@link TimelineDecider} 的动作，语义与 RawStoreService 相同。不需要 Docker。
 */
class TimelineInvariantTests {

    static final Instant T0 = Instant.parse("2026-12-11T02:00:00Z");

    static final class Ver {
        final UUID id = UUID.randomUUID();
        final String hash;
        Instant first;
        Instant last;

        Ver(String hash, Instant first, Instant last) {
            this.hash = hash;
            this.first = first;
            this.last = last;
        }
    }

    static final class Model {
        final List<Ver> versions = new ArrayList<>();
        final Map<Instant, String> sightings = new HashMap<>();

        void land(Instant t, String h, boolean recordSighting) {
            List<Ver> sorted = sorted();
            Ver prev = sorted.stream().filter(v -> !v.first.isAfter(t)).reduce((a, b) -> b).orElse(null);
            Ver next = sorted.stream().filter(v -> v.first.isAfter(t)).findFirst().orElse(null);
            boolean other = sightings.containsKey(t) && !sightings.get(t).equals(h);
            TimelineAction action = TimelineDecider.decide(t, h, row(prev), row(next), other, this::confirmations);
            switch (action) {
                case TimelineAction.Conflict c -> {
                    return;
                }
                case TimelineAction.Seen s -> prev.last = max(prev.last, t);
                case TimelineAction.Split s -> {
                    Instant oldLast = prev.last;
                    prev.last = s.truncatedLastSeen();
                    versions.add(new Ver(h, t, t));
                    versions.add(new Ver(prev.hash, s.resumedFirstSeen(), oldLast));
                }
                case TimelineAction.Extend e -> next.first = t;
                case TimelineAction.NewVersion n -> versions.add(new Ver(h, t, t));
            }
            if (recordSighting) {
                sightings.putIfAbsent(t, h);
            }
        }

        List<Instant> confirmations(VersionRow p) {
            return sightings.entrySet().stream()
                    .filter(e -> e.getValue().equals(p.changeHash()))
                    .map(Map.Entry::getKey)
                    .filter(x -> !x.isBefore(p.firstSeen()) && !x.isAfter(p.lastSeen()))
                    .sorted()
                    .toList();
        }

        List<Ver> sorted() {
            return versions.stream().sorted(Comparator.comparing(v -> v.first)).toList();
        }

        void assertInvariants() {
            List<Ver> s = sorted();
            assertThat(new HashSet<>(s.stream().map(v -> v.first).toList())).hasSize(s.size());
            for (int i = 0; i < s.size(); i++) {
                assertThat(s.get(i).first).isBeforeOrEqualTo(s.get(i).last);
                if (i > 0) {
                    assertThat(s.get(i).hash).as("I1 相邻版本内容不同").isNotEqualTo(s.get(i - 1).hash);
                    assertThat(s.get(i - 1).last).as("I2 区间不相交").isBefore(s.get(i).first);
                }
            }
        }

        static VersionRow row(Ver v) {
            return v == null ? null : new VersionRow(v.id, v.hash, v.first, v.last);
        }

        static Instant max(Instant a, Instant b) {
            return a.isAfter(b) ? a : b;
        }
    }

    static Instant at(int minute) {
        return T0.plus(Duration.ofMinutes(minute));
    }

    @Test
    void invariantsHoldForAnyArrivalOrder() {
        Random rnd = new Random(42);
        String[] hashes = {"A", "B", "C"};
        for (int trial = 0; trial < 5_000; trial++) {
            List<int[]> events = new ArrayList<>();
            List<Integer> minutes = new ArrayList<>();
            for (int m = 0; m < 60; m++) {
                minutes.add(m);
            }
            java.util.Collections.shuffle(minutes, rnd);
            int k = 1 + rnd.nextInt(12);
            for (int i = 0; i < k; i++) {
                events.add(new int[] {minutes.get(i), rnd.nextInt(3)});
            }
            for (int i = rnd.nextInt(3); i > 0; i--) {   // 同一时刻的重复 / 冲突
                events.add(new int[] {events.get(rnd.nextInt(events.size()))[0], rnd.nextInt(3)});
            }
            java.util.Collections.shuffle(events, rnd);

            Model model = new Model();
            for (int[] e : events) {
                model.land(at(e[0]), hashes[e[1]], rnd.nextDouble() < 0.7);
                model.assertInvariants();
            }
        }
    }

    @Test
    void finalTimelineDoesNotDependOnArrivalOrderWhenAllAreSightings() {
        Random rnd = new Random(7);
        for (int trial = 0; trial < 2_000; trial++) {
            List<Integer> minutes = new ArrayList<>();
            for (int m = 0; m < 60; m++) {
                minutes.add(m);
            }
            java.util.Collections.shuffle(minutes, rnd);
            List<Integer> ts = minutes.subList(0, 1 + rnd.nextInt(10)).stream().sorted().toList();
            List<String[]> events = ts.stream().map(t -> new String[] {String.valueOf(t), rnd.nextBoolean() ? "A" : "B"}).toList();

            List<String> expected = new ArrayList<>();       // 按时间排序后的"连续段"
            String runHash = null;
            int runStart = -1;
            int runEnd = -1;
            for (String[] e : events) {
                int t = Integer.parseInt(e[0]);
                if (e[1].equals(runHash)) {
                    runEnd = t;
                } else {
                    if (runHash != null) {
                        expected.add(runHash + runStart + "-" + runEnd);
                    }
                    runHash = e[1];
                    runStart = t;
                    runEnd = t;
                }
            }
            expected.add(runHash + runStart + "-" + runEnd);

            for (int round = 0; round < 5; round++) {
                List<String[]> order = new ArrayList<>(events);
                java.util.Collections.shuffle(order, rnd);
                Model model = new Model();
                order.forEach(e -> model.land(at(Integer.parseInt(e[0])), e[1], true));
                List<String> actual = model.sorted().stream()
                        .map(v -> v.hash + Duration.between(T0, v.first).toMinutes() + "-" + Duration.between(T0, v.last).toMinutes())
                        .toList();
                assertThat(actual).isEqualTo(expected);
            }
        }
    }
}
