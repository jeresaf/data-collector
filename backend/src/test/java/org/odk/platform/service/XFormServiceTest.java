package org.odk.platform.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.odk.platform.domain.XForm;
import org.odk.platform.repository.XFormRepository;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class XFormServiceTest {
    @Mock XFormRepository repository;
    @Mock ExplicitMappingMutationLockService mutationLocks;
    @InjectMocks XFormService service;

    @Test
    void delegatesScopedLookupSaveAndDelete() {
        UUID formId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        XForm form = XForm.builder().id(formId).xmlns("demo")
                .project(org.odk.platform.domain.Project.builder().id(projectId).build()).build();
        when(repository.findByIdAndProjectId(formId, projectId)).thenReturn(Optional.of(form));
        when(repository.existsById(formId)).thenReturn(true);
        when(repository.save(form)).thenReturn(form);
        assertSame(form, service.findByIdAndProjectId(formId, projectId).orElseThrow());
        assertSame(form, service.save(form));
        verify(mutationLocks, org.mockito.Mockito.times(2)).lockProjectForForm(formId);
        service.deleteById(formId);
        verify(mutationLocks).lockProjectForForm(formId);
        verify(repository).deleteById(formId);
    } 
    @Test
    void saveNewFormWithPreassignedIdLocksProjectBeforeInsert() {
        UUID projectId = UUID.randomUUID();
        UUID formId = UUID.randomUUID();
        XForm form = XForm.builder().id(formId).xmlns("new-form")
                .project(org.odk.platform.domain.Project.builder().id(projectId).build()).build();
        when(repository.existsById(formId)).thenReturn(false);
        when(repository.save(form)).thenReturn(form);

        assertSame(form, service.save(form));

        verify(mutationLocks).lockProject(projectId);
    }

}
