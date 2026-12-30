package org.odk.platform.service;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ExplicitNewImageCompletionProfileTest {
    @Test
    void fixedCandidateMatchesIndependentVectorAndDeniesSubstitutions() {
        var b=new ExplicitNewImageCompletionProfile.Context("00000000-0000-0000-0000-000000000001",
                "00000000-0000-0000-0000-000000000002",
                "00000000-0000-0000-0000-000000000003",
                "00000000-0000-0000-0000-000000000004",
                "00000000-0000-0000-0000-000000000005",
                "00000000-0000-0000-0000-000000000006",
                "00000000-0000-0000-0000-000000000007",
                "uuid:00000000-0000-0000-0000-000000000008",
                "uuid:00000000-0000-0000-0000-000000000009",
                "ca2cd79c13f58c109de7056fcda15efd5b471a8ee5c41f869ba2659ff47932c0",
                "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
                "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd",
                "00000000-0000-0000-0000-00000000000a",
                "00000000-0000-0000-0000-00000000000b");
        var m=new ExplicitNewImageCompletionProfile.Media("protected-eabf34e7eeda7903bdbc7ba167526728bb4a0727539079f39df1bb7c01b8ce53.png","image/png",77,"886eca293713dd0dc77ee8c492c64e81359f6e0286b79d5f6df20c506466d1e2");
        var p=new ExplicitNewImageCompletionProfile.Pin(b,"091ae3e012ba5f0c1f5eca8ead30d641439c63dc360a2459eabbae3fc8dde3f3",
                "915add2b79419678d232feca96dc3f9983f9f0e3fd24105f2870e90b0430eac0","ae574916dcc8624be6b43b2a71b27abc6f2788f6d2e535cd63dee93ce6a5f6c5",
                "622fb1437282de17d3b54bb907d9fa143278bb2aa1ad428cb0b13fcfb17b7957","7a08bfc6efdb991eade8a244aa8b657b43db9b8abd7b158d81c4cbbd83d310ec",
                "/data/photo",310,"645a44df5269f92052faffcf7cfbbb0168c0a73171d5cfaa7b7f8824bd96806a",m);
        String child="00000000-0000-0000-0000-00000000000c";
        var a=new ExplicitNewImageCompletionProfile.Attempt(b.project,b.actor,b.work,b.source,b.target,b.attempt,b.form,
                b.clientRequest,b.instance,p.wire,child);
        var c=new ExplicitNewImageCompletionProfile.Completion(b.work,b.source,b.sourceInstance,b.target,b.form,null,
                child,b.instance,p.xmlBytes,p.xmlSha,List.of(m));
        String state="COMPLETED_VERIFIED";
        assertEquals("7db7e551d693b00585477e97794b4e40868eb13e0ada28c37234d5296dbf1a39",ExplicitNewImageCompletionProfile.reconcile(p,state,a,c));
        assertNull(ExplicitNewImageCompletionProfile.reconcile(p,"BOUND_EXACT_CONTENT_ADMISSIBLE",a,c));
        assertNull(ExplicitNewImageCompletionProfile.reconcile(p,state,a,null));
        assertNull(ExplicitNewImageCompletionProfile.reconcile(p,state,
                new ExplicitNewImageCompletionProfile.Attempt(b.project,b.project,b.work,b.source,b.target,b.attempt,b.form,
                        b.clientRequest,b.instance,p.wire,child),c));
        assertNull(ExplicitNewImageCompletionProfile.reconcile(p,state,
                new ExplicitNewImageCompletionProfile.Attempt(b.project,b.actor,b.work,b.source,b.target,b.attempt,b.form,
                        b.form,b.instance,p.wire,child),c));
        assertNull(ExplicitNewImageCompletionProfile.reconcile(p,state,
                new ExplicitNewImageCompletionProfile.Attempt(b.project,b.actor,b.work,b.source,b.target,b.attempt,b.form,
                        b.clientRequest,b.instance,"0".repeat(64),child),c));
        var wrongReceipt=new ExplicitNewImageCompletionProfile.Context(b.project,b.actor,b.work,b.source,b.target,b.form,
                b.attempt,b.sourceInstance,b.instance,b.targetSchema,b.parentEnvelope,b.parentSignature,b.revision,b.form,b.clientRequest);
        assertNull(ExplicitNewImageCompletionProfile.reconcile(new ExplicitNewImageCompletionProfile.Pin(wrongReceipt,
                p.approvalScope,p.inventory,p.reference,p.packageSha,p.wire,p.path,p.xmlBytes,p.xmlSha,m),state,a,c));
        for(var replaced:List.of(
                new ExplicitNewImageCompletionProfile.Completion(b.work,b.source,b.sourceInstance,b.target,b.form,"visit",
                        child,b.instance,p.xmlBytes,p.xmlSha,List.of(m)),
                new ExplicitNewImageCompletionProfile.Completion(b.work,b.source,b.sourceInstance,b.target,b.form,null,
                        b.form,b.instance,p.xmlBytes,p.xmlSha,List.of(m)),
                new ExplicitNewImageCompletionProfile.Completion(b.work,b.source,b.sourceInstance,b.target,b.form,null,
                        child,b.instance,p.xmlBytes+1,p.xmlSha,List.of(m)),
                new ExplicitNewImageCompletionProfile.Completion(b.work,b.source,b.sourceInstance,b.target,b.form,null,
                        child,b.instance,p.xmlBytes,"0".repeat(64),List.of(m)),
                new ExplicitNewImageCompletionProfile.Completion(b.work,b.source,b.sourceInstance,b.target,b.form,null,
                        child,b.instance,p.xmlBytes,p.xmlSha,List.of()),
                new ExplicitNewImageCompletionProfile.Completion(b.work,b.source,b.sourceInstance,b.target,b.form,null,
                        child,b.instance,p.xmlBytes,p.xmlSha,List.of(m,m)),
                new ExplicitNewImageCompletionProfile.Completion(b.work,b.source,b.sourceInstance,b.target,b.form,null,
                        child,b.instance,p.xmlBytes,p.xmlSha,List.of(new ExplicitNewImageCompletionProfile.Media(m.filename,
                                "image/jpeg",m.bytes,m.sha))),
                new ExplicitNewImageCompletionProfile.Completion(b.work,b.source,b.sourceInstance,b.target,b.form,null,
                        child,b.instance,p.xmlBytes,p.xmlSha,List.of(new ExplicitNewImageCompletionProfile.Media(m.filename,
                                m.mime,m.bytes,"0".repeat(64)))))) {
            assertNull(ExplicitNewImageCompletionProfile.reconcile(p,state,a,replaced));
        }
    }
}
