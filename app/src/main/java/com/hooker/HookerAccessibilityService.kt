package com.hooker

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.util.Log
import android.view.accessibility.AccessibilityEvent

/** Diagnostic-only service: no clicks, typing, launching, or submissions. */
class HookerAccessibilityService : AccessibilityService() {
 companion object {
  private const val TAG="Hooker"
  @Volatile private var activeService:HookerAccessibilityService?=null
  @Volatile private var targetPackages:Set<String> = emptySet()
  @Volatile var latestDump:String?=null; private set
  @Volatile internal var latestCaptureStatus:CaptureStatus=CaptureStatus.IDLE; private set
  @Volatile internal var latestTreeCoverage:String="UNKNOWN"; private set
  fun configureTargetPackages(packages:Set<String>){targetPackages=packages.toSet()}
  fun armTreeDump():Boolean=activeService?.armDump()?:false
  fun isConnected()=activeService!=null
 }
 private val attempts=CaptureAttemptController(maxAttempts=5)
 override fun onServiceConnected(){
  super.onServiceConnected()
  activeService=this
  serviceInfo=serviceInfo.apply { flags=flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
  Log.i(TAG,"Read-only multi-window diagnostics connected")
 }
 private fun armDump():Boolean {
  if(targetPackages.isEmpty())return false
  attempts.arm();latestDump=null;latestTreeCoverage="UNKNOWN";latestCaptureStatus=CaptureStatus.ARMED
  return true
 }
 override fun onAccessibilityEvent(event:AccessibilityEvent?) {
  if(event==null || !attempts.session.beginAttempt())return
  val targets=targetPackages
  val eventPkg=event.packageName?.toString()?:return
  if(eventPkg !in targets)return
  if(event.eventType!=AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
     event.eventType!=AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
     event.eventType!=AccessibilityEvent.TYPE_WINDOWS_CHANGED)return
  captureInteractiveWindows(targets,eventPkg,event.eventType,event.windowId)
 }
 private fun captureInteractiveWindows(targets:Set<String>,eventPackage:String,eventType:Int,eventWindowId:Int) {
  val windows=try { getWindows() } catch(error:Exception) {
   recordUnavailable(EnumerationState.FAILED,eventPackage,eventType,eventWindowId)
   Log.w(TAG,"Window enumeration failed",error)
   return
  }
  if(windows==null) {
   recordUnavailable(EnumerationState.UNAVAILABLE,eventPackage,eventType,eventWindowId)
   return
  }
  if(windows.isEmpty()) {
   val empty=MultiWindowCaptureOrchestrator.capture<android.view.accessibility.AccessibilityNodeInfo>(
    emptyList(),targets,acquireRoot={null},packageName={null},dump={_,_->TreeDumpResult("",TreeTraversalSummary(TraversalStatus.FAILED,0,0,emptySet(),"EmptySnapshot"))},recycle={}
   )
   applyAttemptResult(empty.copy(triggerPackage=eventPackage,triggerEventType=eventType,triggerWindowId=eventWindowId))
   return
  }
  val owned=windows.toList()
  try {
   val descriptors=owned.map { window ->
    val bounds=Rect()
    window.getBoundsInScreen(bounds)
    WindowDescriptor(window.id,window.type,"[${bounds.left},${bounds.top},${bounds.right},${bounds.bottom}]")
   }
   val result=MultiWindowCaptureOrchestrator.capture(
    windows=descriptors,
    targets=targets,
    minimumTargetWindowsForUnverifiedCapture=2,
    acquireRoot={ descriptor -> owned.firstOrNull { it.id==descriptor.id }?.root },
    packageName={ root -> root.packageName?.toString() },
    dump={ pkg,root -> AccessibilityTreeDumper.dumpResult(pkg,root) },
    recycle={ root -> root.recycle() },
    triggerPackage=eventPackage,
    triggerEventType=eventType,
    triggerWindowId=eventWindowId
   )
   applyAttemptResult(result)
  } catch(error:Exception) {
   attempts.session.fail();latestDump=null;latestCaptureStatus=CaptureStatus.FAILED_CAPTURE
   Log.e(TAG,"Multi-window diagnostic capture failed",error)
  } finally {
   CaptureResourceCleanup.recycleAll(owned) { it.recycle() }
  }
 }
 private fun renderResult(result:MultiWindowCaptureResult)=buildString {
  appendLine("HOOKER_MULTI_WINDOW_BEGIN")
  appendLine("coverage=${result.status}")
  appendLine("enumerationState=${result.enumerationState}")
  appendLine("chatgptPresence=${result.chatgptPresence}")
  appendLine("qualifiedPaneCount=${result.qualifiedPaneCount}")
  appendLine("treeCompleteCount=${result.completeTreeCount}")
  appendLine("treeTruncatedCount=${result.truncatedTreeCount}")
  appendLine("treeFailedCount=${result.failedTreeCount}")
  appendLine("triggerPackage=${result.triggerPackage}")
  appendLine("triggerEventType=${result.triggerEventType}")
  appendLine("triggerWindowId=${result.triggerWindowId}")
  appendLine("triggerSnapshotMismatch=${result.triggerSnapshotMismatch}")
  appendLine("discoveredWindows=${result.discoveredWindows}")
  appendLine("uniqueWindows=${result.uniqueWindows}")
  appendLine("targetWindows=${result.targetWindows}")
  appendLine("capturedWindows=${result.capturedWindows}")
  appendLine("capturedTargetWindowCount=${result.capturedTargetWindowCount}")
  result.records.forEach { record ->
   appendLine("WINDOW id=${record.windowId} type=${record.windowType} bounds=${record.bounds} package=${record.packageName} identity=${record.identityCategory} status=${record.status} paneRole=${record.paneRole} treeStatus=${record.treeSummary?.status ?: "UNKNOWN"} truncationReasons=${record.treeSummary?.truncationReasons?.joinToString(",") ?: "none"}")
   record.dump?.let(::append)
  }
  appendLine("HOOKER_MULTI_WINDOW_END")
 }
 private fun applyAttemptResult(result:MultiWindowCaptureResult) {
  latestCaptureStatus=attempts.record(result,::renderResult)
  latestDump=attempts.session.retainedOutput
  latestTreeCoverage=when {
   result.failedTreeCount>0 -> if(result.truncatedTreeCount>0) "MIXED_TRUNCATED_AND_FAILED" else "FAILED"
   result.truncatedTreeCount>0 -> "TRUNCATED"
   result.completeTreeCount>0 -> "COMPLETE"
   else -> "UNKNOWN"
  }
 }
 private fun recordUnavailable(state:EnumerationState,eventPackage:String,eventType:Int,eventWindowId:Int) {
  val result=MultiWindowCaptureOrchestrator.capture<android.view.accessibility.AccessibilityNodeInfo>(
   windows=null,targets=targetPackages,acquireRoot={null},packageName={null},dump={_,_->TreeDumpResult("",TreeTraversalSummary(TraversalStatus.FAILED,0,0,emptySet(),"EnumerationUnavailable"))},recycle={},
   triggerPackage=eventPackage,triggerEventType=eventType,triggerWindowId=eventWindowId,
   enumerationFailure=state==EnumerationState.FAILED
  )
  applyAttemptResult(result.copy(enumerationState=state))
  Log.w(TAG,"Multi-window capture unavailable: $state attempt=${attempts.attemptCount}/5")
 }
 override fun onInterrupt(){
  if(attempts.session.armed){attempts.interrupt();latestDump=null;latestCaptureStatus=CaptureStatus.FAILED_SERVICE_INTERRUPTED}
  Log.w(TAG,"Accessibility service interrupted")
 }
 override fun onDestroy(){
  if(activeService===this){
   if(attempts.session.armed){attempts.destroy();latestDump=null;latestCaptureStatus=CaptureStatus.FAILED_SERVICE_STOPPED}
   activeService=null
  }
  attempts.destroy()
  super.onDestroy()
 }
}
