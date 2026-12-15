package org.odk.platform.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.odk.platform.domain.FormVersion;
import org.odk.platform.domain.Project;
import org.odk.platform.domain.XForm;
import java.util.Optional;
import org.odk.platform.repository.FormVersionRepository;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class FormVersionServiceTest {
    @Mock FormVersionRepository repository;
    @Mock ExplicitMappingMutationLockService mutationLocks;
    @InjectMocks FormVersionService service;

    @Test
    void delegatesLatestLookupAndPersistence() {
        UUID formId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        FormVersion version = FormVersion.builder().id(UUID.randomUUID()).version("2")
                .form(XForm.builder().project(Project.builder().id(projectId).build()).build()).build();
        when(repository.findLatestByFormId(formId)).thenReturn(Optional.of(version));
        when(repository.existsById(version.getId())).thenReturn(true);
        when(repository.save(version)).thenReturn(version);
        assertSame(version, service.findLatestByFormId(formId).orElseThrow());
        assertSame(version, service.save(version));
        verify(mutationLocks).lockProjectForVersion(version.getId());
        assertFalse(service.existsById(UUID.randomUUID()));
    }

    @Test
    void saveSerializesSchemaMutationOnProjectParent() {
        UUID projectId = UUID.randomUUID();
        FormVersion version = FormVersion.builder().id(UUID.randomUUID())
                .form(XForm.builder().project(Project.builder().id(projectId).build()).build())
                .build();
        when(repository.existsById(version.getId())).thenReturn(false);
        when(repository.save(version)).thenReturn(version);

        assertSame(version, service.save(version));

        verify(mutationLocks).lockProject(projectId);
        verify(repository).save(version);
    }

    @Test
    void deleteSerializesSchemaMutationOnProjectParent() {
        UUID versionId = UUID.randomUUID();

        service.deleteById(versionId);

        verify(mutationLocks).lockProjectForVersion(versionId);
        verify(repository).deleteById(versionId);
    }
}
