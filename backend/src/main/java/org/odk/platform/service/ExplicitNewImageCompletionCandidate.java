package org.odk.platform.service;

/** Adapt authenticated, independently verified generic status to candidate evidence.
 * This does not provide a receipt registry, commit authority or acknowledgement. */
final class ExplicitNewImageCompletionCandidate {
    private ExplicitNewImageCompletionCandidate() {}

    static String inspect(ExplicitNewImageCompletionProfile.Pin pin,RecordWorkService.AttemptStatus status) {
        try {
            if(status==null || status.state()!=RecordWorkService.AttemptState.COMPLETED_VERIFIED) return null;
            var a=status.attempt();
            var c=status.completion();
            if(c==null || c.attachments()==null || c.attachments().size()!=1) return null;
            var media=c.attachments().get(0);
            var attempt=new ExplicitNewImageCompletionProfile.Attempt(
                    a.projectId().toString(),a.actorId().toString(),a.workId().toString(),a.sourceId().toString(),
                    a.targetVersionId().toString(),a.attemptId().toString(),a.formId().toString(),
                    a.clientRequestId().toString(),a.instanceId(),a.wireSha256(),a.acceptedSubmissionId().toString());
            var completion=new ExplicitNewImageCompletionProfile.Completion(c.workId().toString(),
                    c.sourceSubmissionId().toString(),c.sourceInstanceId(),c.targetFormVersionId().toString(),
                    c.formId().toString(),c.visitKey(),c.submissionId().toString(),c.instanceId(),c.xmlBytes(),
                    c.xmlSha256(),java.util.List.of(new ExplicitNewImageCompletionProfile.Media(
                            media.filename(),media.mime(),media.bytes(),media.sha256())));
            return ExplicitNewImageCompletionProfile.reconcile(pin,status.state().name(),attempt,completion);
        } catch(RuntimeException failure) { return null; }
    }
}
