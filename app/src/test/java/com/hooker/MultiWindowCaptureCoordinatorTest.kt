package com.hooker

import org.junit.Assert.*
import org.junit.Test

private fun td(text:String)=TreeDumpResult(text,TreeTraversalSummary(TraversalStatus.COMPLETE,1,1,emptySet()))

class MultiWindowCaptureCoordinatorTest {
 private val targets=setOf("com.openai.chatgpt","com.deepseek.chat")
 private fun w(id:Int)=WindowDescriptor(id,1,"[0,0,500,400]")
 private data class FakeRoot(val id:Int,val pkg:String?)

 private fun capture(
  windows:List<WindowDescriptor>?,
  roots:Map<Int,FakeRoot?>,
  recycled:MutableList<FakeRoot> = mutableListOf(),
  dumped:MutableList<FakeRoot> = mutableListOf()
 )=MultiWindowCaptureOrchestrator.capture(
  windows=windows,targets=targets,
  acquireRoot={ descriptor -> roots[descriptor.id] },
  packageName={ it.pkg },
  dump={ _,root -> dumped+=root;td("tree-${root.id}") },
  recycle={ recycled+=it }
 )

 @Test fun twoSamePackageWindowsAreCapturedWithoutClaimingTwoPanes(){
  val r=capture(listOf(w(1),w(2)),mapOf(1 to FakeRoot(1,targets.first()),2 to FakeRoot(2,targets.first())))
  assertEquals(CoverageStatus.WINDOWS_CAPTURED_PANE_UNVERIFIED,r.status);assertEquals(2,r.capturedWindows)
  assertEquals(0,r.qualifiedPaneCount);assertTrue(r.records.all{it.paneRole==PaneRole.UNKNOWN})
 }
 @Test fun nonTargetIsExcludedOnlyAfterPackageWasRead(){
  val r=capture(listOf(w(1),w(2),w(3)),mapOf(1 to FakeRoot(1,targets.first()),2 to FakeRoot(2,"com.android.systemui"),3 to FakeRoot(3,targets.first())))
  assertEquals(CoverageStatus.WINDOWS_CAPTURED_PANE_UNVERIFIED,r.status)
  assertEquals(1,r.records.count{it.status==WindowCaptureStatus.EXCLUDED_NON_TARGET})
 }
 @Test fun unknownRootBlocksCompleteAndRequiresFreshAttempt(){
  val r=capture(listOf(w(1),w(2)),mapOf(1 to FakeRoot(1,targets.first()),2 to null))
  assertEquals(CoverageStatus.UNAVAILABLE,r.status);assertTrue(r.retryRequired);assertEquals(1,r.capturedWindows)
 }
 @Test fun missingPackageIdentityIsUnknownNotNonTarget(){
  val r=capture(listOf(w(1),w(2)),mapOf(1 to FakeRoot(1,null),2 to FakeRoot(2,targets.first())))
  assertEquals(CoverageStatus.UNAVAILABLE,r.status)
  assertFalse(r.records.any{it.status==WindowCaptureStatus.EXCLUDED_NON_TARGET})
 }
 @Test fun fullyIdentifiedNonTargetOnlySnapshotRequestsBoundedRetry(){
  val r=capture(listOf(w(1),w(2)),mapOf(1 to FakeRoot(1,"com.android.systemui"),2 to FakeRoot(2,"com.android.systemui")))
  assertEquals(CoverageStatus.UNAVAILABLE,r.status);assertTrue(r.retryRequired);assertEquals(0,r.capturedWindows)
 }
 @Test fun sameAcquiredRootIsUsedForIdentityAndDumpAndRecycledExactlyOnce(){
  val first=FakeRoot(1,targets.first());val second=FakeRoot(2,targets.first())
  val recycled=mutableListOf<FakeRoot>();val dumped=mutableListOf<FakeRoot>()
  val r=MultiWindowCaptureOrchestrator.capture(
   listOf(w(1),w(2)),targets,2,
   acquireRoot={ if(it.id==1)first else second },
   packageName={ it.pkg },
   dump={ _,root -> dumped+=root;td("tree-${root.id}") },
   recycle={ recycled+=it }
  )
  assertEquals(CoverageStatus.WINDOWS_CAPTURED_PANE_UNVERIFIED,r.status)
  assertSame(first,dumped[0]);assertSame(second,dumped[1])
  assertSame(first,recycled[0]);assertSame(second,recycled[1]);assertEquals(2,recycled.size)
 }
 @Test fun rootGetterIsInvokedExactlyOncePerWindow(){
  val calls=mutableMapOf<Int,Int>();val recycled=mutableListOf<FakeRoot>()
  val roots=mapOf(1 to FakeRoot(1,targets.first()),2 to FakeRoot(2,targets.first()))
  val r=MultiWindowCaptureOrchestrator.capture(
   listOf(w(1),w(2)),targets,2,
   acquireRoot={ d -> calls[d.id]=(calls[d.id]?:0)+1;roots[d.id] },
   packageName={it.pkg},dump={_,root->td("tree-${root.id}")},recycle={recycled+=it}
  )
  assertEquals(CoverageStatus.WINDOWS_CAPTURED_PANE_UNVERIFIED,r.status);assertEquals(mapOf(1 to 1,2 to 1),calls);assertEquals(2,recycled.size)
 }
 @Test fun unknownPackageRootIsStillRecycledExactlyOnce(){
  val root=FakeRoot(1,null);val recycled=mutableListOf<FakeRoot>()
  val r=MultiWindowCaptureOrchestrator.capture(listOf(w(1)),targets,2,{root},{it.pkg},{_,_->td("unused")},{recycled+=it})
  assertEquals(CoverageStatus.UNAVAILABLE,r.status);assertEquals(listOf(root),recycled)
 }
 @Test fun packageIdentityExceptionDoesNotDumpAndStillRecycles(){
  val root=FakeRoot(1,targets.first());val recycled=mutableListOf<FakeRoot>();var dumpCalls=0
  val r=MultiWindowCaptureOrchestrator.capture(
   listOf(w(1)),targets,2,{root},{throw IllegalStateException("package read")},{_,_->dumpCalls++;td("tree")},{recycled+=it}
  )
  assertEquals(CoverageStatus.UNAVAILABLE,r.status);assertTrue(r.retryRequired)
  assertEquals(0,dumpCalls);assertEquals(listOf(root),recycled)
 }
 @Test fun acquisitionExceptionIsUnknownAndDoesNotInventNonTarget(){
  val r=MultiWindowCaptureOrchestrator.capture(
   listOf(w(1),w(2)),targets,2,
   acquireRoot={ if(it.id==1) error("root getter") else FakeRoot(2,targets.first()) },
   packageName={it.pkg},dump={_,_->td("tree")},recycle={}
  )
  assertEquals(CoverageStatus.UNAVAILABLE,r.status)
  assertFalse(r.records.any{it.status==WindowCaptureStatus.EXCLUDED_NON_TARGET})
 }
 @Test fun onePaneIsPartial(){
  val r=capture(listOf(w(1)),mapOf(1 to FakeRoot(1,targets.first())))
  assertEquals(CoverageStatus.PARTIAL,r.status)
 }
 @Test fun dumpFailureFailsAndRecyclesRoot(){
  val root=FakeRoot(1,targets.first());val recycled=mutableListOf<FakeRoot>()
  val r=MultiWindowCaptureOrchestrator.capture(listOf(w(1)),targets,2,{root},{it.pkg},{_,_->error("dump failed")},{recycled+=it})
  assertEquals(CoverageStatus.FAILED,r.status);assertEquals(listOf(root),recycled)
  assertEquals(1,r.failedTreeCount)
  assertEquals(TraversalStatus.FAILED,r.records.single().treeSummary?.status)
 }
 @Test fun recycleExceptionDoesNotCauseDoubleRecycleOrLoseCapturedTree(){
  val root=FakeRoot(1,targets.first());var recycleCalls=0
  val r=MultiWindowCaptureOrchestrator.capture(listOf(w(1)),targets,1,{root},{it.pkg},{_,_->td("tree")},{recycleCalls++;throw IllegalStateException("recycle")})
  assertEquals(CoverageStatus.WINDOWS_CAPTURED_PANE_UNVERIFIED,r.status);assertEquals(1,recycleCalls);assertEquals("tree",r.records.single().dump)
 }
 @Test fun emptyOrUnavailableListIsUnavailable(){
  assertEquals(CoverageStatus.UNAVAILABLE,capture(emptyList(),emptyMap()).status)
  assertEquals(CoverageStatus.UNAVAILABLE,capture(null,emptyMap()).status)
 }
 @Test fun emptySuccessfulSnapshotIsUnknownNotNegativeAbsence(){
  val r=capture(emptyList(),emptyMap())
  assertEquals(EnumerationState.EMPTY_SNAPSHOT,r.enumerationState)
  assertEquals(ChatGptPresence.UNKNOWN,r.chatgptPresence)
 }
 @Test fun nullSnapshotIsUnknownNotNegativeAbsence(){
  val r=capture(null,emptyMap())
  assertEquals(EnumerationState.UNAVAILABLE,r.enumerationState)
  assertEquals(ChatGptPresence.UNKNOWN,r.chatgptPresence)
 }
 @Test fun enumerationExceptionIsUnknownNotNegativeAbsence(){
  val r=MultiWindowCaptureOrchestrator.capture<FakeRoot>(null,targets,acquireRoot={null},packageName={it.pkg},dump={_,_->td("unused")},recycle={},enumerationFailure=true)
  assertEquals(EnumerationState.FAILED,r.enumerationState)
  assertEquals(ChatGptPresence.UNKNOWN,r.chatgptPresence)
 }
 @Test fun resolvedDeepSeekOnlySnapshotHasBoundedNegativeObservation(){
  val r=capture(listOf(w(1)),mapOf(1 to FakeRoot(1,"com.deepseek.chat")))
  assertEquals(ChatGptPresence.NOT_OBSERVED_IN_RETURNED_DEFAULT_DISPLAY_SNAPSHOT,r.chatgptPresence)
 }
 @Test fun anyUnknownIdentityPreventsNegativeObservation(){
  val r=capture(listOf(w(1),w(2)),mapOf(1 to FakeRoot(1,"com.deepseek.chat"),2 to null))
  assertEquals(ChatGptPresence.UNKNOWN,r.chatgptPresence)
 }
 @Test fun exactChatGptPackageIsObserved(){
  val r=capture(listOf(w(1)),mapOf(1 to FakeRoot(1,"com.openai.chatgpt")))
  assertEquals(ChatGptPresence.OBSERVED,r.chatgptPresence)
 }
 @Test fun treeTraversalOutcomeDoesNotOverwriteWindowCoverage(){
  val r=MultiWindowCaptureOrchestrator.capture(
   listOf(w(1),w(2)),targets,2,
   acquireRoot={FakeRoot(it.id,targets.first())},packageName={it.pkg},
   dump={_,root->if(root.id==1)
    TreeDumpResult("truncated",TreeTraversalSummary(TraversalStatus.TRUNCATED,3000,20,setOf(TruncationReason.NODE_LIMIT)))
   else TreeDumpResult("failed",TreeTraversalSummary(TraversalStatus.FAILED,7,3,emptySet(),"IllegalStateException"))},
   recycle={}
  )
  assertEquals(CoverageStatus.WINDOWS_CAPTURED_PANE_UNVERIFIED,r.status)
  assertEquals(0,r.qualifiedPaneCount)
  assertEquals(1,r.truncatedTreeCount)
  assertEquals(1,r.failedTreeCount)
  assertEquals(0,r.completeTreeCount)
 }
 @Test fun oneCompleteAndOneTruncatedTreeRemainDistinctInAggregate(){
  val r=MultiWindowCaptureOrchestrator.capture(
   listOf(w(1),w(2)),targets,2,
   acquireRoot={FakeRoot(it.id,targets.first())},packageName={it.pkg},
   dump={_,root->if(root.id==1)
    TreeDumpResult("complete",TreeTraversalSummary(TraversalStatus.COMPLETE,12,4,emptySet()))
   else TreeDumpResult("truncated",TreeTraversalSummary(TraversalStatus.TRUNCATED,3000,40,setOf(TruncationReason.DEPTH_LIMIT)))},
   recycle={}
  )
  assertEquals(CoverageStatus.WINDOWS_CAPTURED_PANE_UNVERIFIED,r.status)
  assertEquals(1,r.completeTreeCount)
  assertEquals(1,r.truncatedTreeCount)
  assertEquals(0,r.failedTreeCount)
 }
 @Test fun chatGptTriggerWithDeepSeekOnlySnapshotRequiresRetry(){
  val r=MultiWindowCaptureOrchestrator.capture(
   listOf(w(1),w(2)),targets,2,
   acquireRoot={FakeRoot(it.id,"com.deepseek.chat")},packageName={it.pkg},
   dump={_,root->td("deepseek-${root.id}")},recycle={},
   triggerPackage="com.openai.chatgpt",triggerEventType=32,triggerWindowId=1
  )
  assertTrue(r.triggerSnapshotMismatch)
  assertTrue(r.retryRequired)
  assertEquals(CoverageStatus.UNAVAILABLE,r.status)
  assertEquals(ChatGptPresence.NOT_OBSERVED_IN_RETURNED_DEFAULT_DISPLAY_SNAPSHOT,r.chatgptPresence)
 }
 @Test fun deepSeekTriggerWithChatGptOnlySnapshotRequiresRetry(){
  val r=MultiWindowCaptureOrchestrator.capture(
   listOf(w(1),w(2)),targets,2,
   acquireRoot={FakeRoot(it.id,"com.openai.chatgpt")},packageName={it.pkg},
   dump={_,root->td("chatgpt-${root.id}")},recycle={},
   triggerPackage="com.deepseek.chat",triggerEventType=32,triggerWindowId=2
  )
  assertTrue(r.triggerSnapshotMismatch)
  assertTrue(r.retryRequired)
  assertEquals(CoverageStatus.UNAVAILABLE,r.status)
  assertEquals(ChatGptPresence.OBSERVED,r.chatgptPresence)
 }
 @Test fun matchingTriggerAndSnapshotDoesNotRequireMismatchRetry(){
  val r=MultiWindowCaptureOrchestrator.capture(
   listOf(w(1),w(2)),targets,2,
   acquireRoot={FakeRoot(it.id,"com.openai.chatgpt")},packageName={it.pkg},
   dump={_,root->td("chatgpt-${root.id}")},recycle={},
   triggerPackage="com.openai.chatgpt",triggerEventType=32,triggerWindowId=1
  )
  assertFalse(r.triggerSnapshotMismatch)
  assertFalse(r.retryRequired)
  assertEquals(CoverageStatus.WINDOWS_CAPTURED_PANE_UNVERIFIED,r.status)
 }
 @Test fun duplicateIdsAreCapturedOnce(){
  val r=capture(listOf(w(1),w(1),w(2)),mapOf(1 to FakeRoot(1,targets.first()),2 to FakeRoot(2,targets.first())))
  assertEquals(2,r.capturedWindows);assertEquals(1,r.records.count{it.status==WindowCaptureStatus.DUPLICATE})
 }
}


class CaptureAttemptControllerTest {
 private val targets=setOf("com.openai.chatgpt","com.deepseek.chat")
 private data class Root(val id:Int,val pkg:String?)
 private fun partialUnknown(tree:String):MultiWindowCaptureResult =
  MultiWindowCaptureOrchestrator.capture(
   listOf(WindowDescriptor(1,1,"pane-a"),WindowDescriptor(2,1,"pane-b")),
   targets,2,
   acquireRoot={ if(it.id==1)Root(1,targets.first()) else null },
   packageName={it.pkg},
   dump={_,_->td(tree)},
   recycle={}
  )
 private fun render(r:MultiWindowCaptureResult)=r.records.mapNotNull{it.dump}.joinToString("|")

 @Test fun retryKeepsSessionArmedAndPublishesNoIntermediateOutput(){
  val controller=CaptureAttemptController(maxAttempts=2);controller.arm()
  val status=controller.record(partialUnknown("stale-pane"),::render)
  assertEquals(CaptureStatus.WAITING_FOR_ROOT,status)
  assertTrue(controller.session.armed)
  assertNull(controller.session.retainedOutput)
  assertEquals(1,controller.attemptCount)
 }
 @Test fun exhaustionRetainsOnlyFinalAttemptsValidatedPaneAsPartial(){
  val controller=CaptureAttemptController(maxAttempts=2);controller.arm()
  controller.record(partialUnknown("stale-pane"),::render)
  val status=controller.record(partialUnknown("final-pane"),::render)
  assertEquals(CaptureStatus.PARTIAL_COVERAGE,status)
  assertFalse(controller.session.armed)
  assertEquals("final-pane",controller.session.retainedOutput)
  assertFalse(controller.session.retainedOutput!!.contains("stale-pane"))
  assertEquals(2,controller.attemptCount)
 }
 private fun triggerMismatch():MultiWindowCaptureResult =
  MultiWindowCaptureOrchestrator.capture(
   listOf(WindowDescriptor(1,1,"deepseek-a"),WindowDescriptor(2,1,"deepseek-b")),
   targets,2,
   acquireRoot={Root(it.id,"com.deepseek.chat")},
   packageName={it.pkg},dump={_,root->td("stale-deepseek-${root.id}")},recycle={},
   triggerPackage="com.openai.chatgpt",triggerEventType=32,triggerWindowId=9
  )

 @Test fun triggerMismatchRemainsArmedWithoutPublishingIntermediateOutput(){
  val controller=CaptureAttemptController(maxAttempts=2);controller.arm()
  val status=controller.record(triggerMismatch(),::render)
  assertEquals(CaptureStatus.WAITING_FOR_ROOT,status)
  assertTrue(controller.session.armed)
  assertNull(controller.session.retainedOutput)
  assertEquals(1,controller.attemptCount)
 }

 @Test fun exhaustionRetainsOnlyFinalTriggerValidatedPartialAttempt(){
  val controller=CaptureAttemptController(maxAttempts=2);controller.arm()
  controller.record(triggerMismatch(),::render)
  val finalAttempt=MultiWindowCaptureOrchestrator.capture(
   listOf(WindowDescriptor(1,1,"chatgpt"),WindowDescriptor(2,1,"unavailable")),
   targets,2,
   acquireRoot={if(it.id==1)Root(1,"com.openai.chatgpt") else null},
   packageName={it.pkg},dump={_,_->td("final-chatgpt")},recycle={},
   triggerPackage="com.openai.chatgpt",triggerEventType=32,triggerWindowId=10
  )
  assertFalse(finalAttempt.triggerSnapshotMismatch)
  assertTrue(finalAttempt.retryRequired)
  assertEquals(CaptureStatus.PARTIAL_COVERAGE,controller.record(finalAttempt,::render))
  assertFalse(controller.session.armed)
  assertEquals("final-chatgpt",controller.session.retainedOutput)
  assertFalse(controller.session.retainedOutput!!.contains("stale-deepseek"))
 }

 @Test fun exhaustedTriggerMismatchIsNeverRetainedAsPartial(){
  val controller=CaptureAttemptController(maxAttempts=2);controller.arm()
  controller.record(triggerMismatch(),::render)
  assertEquals(CaptureStatus.FAILED_ROOT_VALIDATION,controller.record(triggerMismatch(),::render))
  assertFalse(controller.session.armed)
  assertNull(controller.session.retainedOutput)
 }
 @Test fun exhaustedNoTargetSnapshotFailsAndClearsOutput(){
  val controller=CaptureAttemptController(maxAttempts=2);controller.arm()
  val noTarget=MultiWindowCaptureOrchestrator.capture(
   listOf(WindowDescriptor(1,1,"system")),targets,2,
   acquireRoot={Root(1,"com.android.systemui")},
   packageName={it.pkg},dump={_,_->td("must-not-dump")},recycle={}
  )
  assertEquals(CaptureStatus.WAITING_FOR_ROOT,controller.record(noTarget,::render))
  assertEquals(CaptureStatus.FAILED_ROOT_VALIDATION,controller.record(noTarget,::render))
  assertFalse(controller.session.armed)
  assertNull(controller.session.retainedOutput)
 }
}
