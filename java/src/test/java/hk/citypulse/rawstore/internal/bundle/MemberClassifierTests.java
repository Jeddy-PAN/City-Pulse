package hk.citypulse.rawstore.internal.bundle;

import static org.assertj.core.api.Assertions.assertThat;

import hk.citypulse.rawstore.internal.bundle.MemberClassifier.Kind;
import hk.citypulse.rawstore.internal.bundle.MemberClassifier.Member;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;

class MemberClassifierTests {

    static final String DIR = "https%3A%2F%2Fdata.weather.gov.hk%2FweatherAPI%2Fhko_data%2Fregional-weather%2F/";
    static final Set<String> EXPECTED = Set.of("latest_1min_temperature.csv");

    @Test
    void classifiesSampleMembers() {
        assertThat(MemberClassifier.classify(DIR, EXPECTED)).isNull();

        Member data = MemberClassifier.classify(DIR + "20261209-0018-latest_1min_temperature.csv", EXPECTED);
        assertThat(data.kind()).isEqualTo(Kind.DATA);
        assertThat(data.archivedAt()).isEqualTo(Instant.parse("2026-12-08T16:18:00Z"));   // 00:18 HKT

        assertThat(MemberClassifier.classify(DIR + "20250312-0000-data-dictionary.pdf", EXPECTED).kind())
                .isEqualTo(Kind.DICTIONARY);
        Member old = MemberClassifier.classify(DIR + "2021-05-19-data-dictionary.pdf", EXPECTED);
        assertThat(old.kind()).isEqualTo(Kind.DICTIONARY);
        assertThat(old.archivedAt()).isEqualTo(Instant.parse("2021-05-18T16:00:00Z"));
    }

    @Test
    void unexpectedFilesAreUnknown() {
        assertThat(MemberClassifier.classify(DIR + "20261209-0018-latest_1min_humidity.csv", EXPECTED).kind())
                .isEqualTo(Kind.UNKNOWN);
        assertThat(MemberClassifier.classify(DIR + "20261399-0018-latest_1min_temperature.csv", EXPECTED).kind())
                .isEqualTo(Kind.UNKNOWN);
        assertThat(MemberClassifier.classify("readme.txt", EXPECTED).kind()).isEqualTo(Kind.UNKNOWN);
    }

    @Test
    void ordersByArchivedAtThenPath() {
        Member a = MemberClassifier.classify(DIR + "20261209-0018-latest_1min_temperature.csv", EXPECTED);
        Member b = MemberClassifier.classify(DIR + "20261209-0008-latest_1min_temperature.csv", EXPECTED);

        assertThat(java.util.stream.Stream.of(a, b).sorted(MemberClassifier.ORDER).toList()).containsExactly(b, a);
    }
}
