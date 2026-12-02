package org.odk.platform.repository;

import org.junit.jupiter.api.Test;
import org.odk.platform.domain.Submission;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

class SubmissionRepositorySourceFilterTest {

    @Test
    void sourceCountAndListAgreeAndLargePageDoesNotOverflow() {
        SubmissionRepository repository = mock(SubmissionRepository.class, CALLS_REAL_METHODS);
        UUID project = UUID.randomUUID();
        Submission current = new Submission();
        current.setMetadata(Map.of("sourceClient", "ODK Collect"));
        Submission legacy = new Submission();
        legacy.setMetadata(Map.of("source", "ODK Collect"));
        Submission other = new Submission();
        other.setMetadata(Map.of("sourceClient", "Other", "source", "ODK Collect"));

        doReturn(new PageImpl<>(List.of(current, legacy, other)))
                .when(repository).findSubmissionsBase(project, null, null, null, null,
                        null, null, Pageable.unpaged());

        var page = repository.findSubmissions(project, null, null, null, "ODK Collect",
                null, null, null, new SubmissionRepository.OffsetLimitPageable(1, Integer.MAX_VALUE));

        assertEquals(List.of(legacy), page.getContent());
        assertEquals(2, page.getTotalElements());
        assertEquals(2, repository.countSubmissions(project, null, null, null, "ODK Collect",
                null, null, null));
    }
}
