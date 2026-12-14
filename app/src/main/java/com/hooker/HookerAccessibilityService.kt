package com.hooker

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.util.Log
import android.view.accessibility.AccessibilityEvent

/** Diagnostic-only service: no clicks, typing, launching, or submissions. */
class HookerAccessibilityService : AccessibilityService() {
 companion object {
  private const val TAG="Hooker"; private const val MAX_ROOT_ATTEMPTS=5
  @Volatile private var activeService:HookerAccessibilityService?=null
  @Volatile private var targetPackages:Set<String> = emptySet()
  @Volatile var latestDump:String?=null; private set
  @Volatile internal var latestCaptureStatus:CaptureStatus=CaptureStatus.IDLE; private set
  fun configureTargetPackages(packages:Set<String>){targetPackages=packages.toSet()}
  fun armTreeDump():Boolean=activeService?.armDump()?:false
  fun isConnected()=activeService!=null
 }
 private val session=CaptureSessionState()
 private val retry=RootRetryPolicy(MAX_ROOT_ATTEMPTS)
 override fun onServiceConnected(){
  super.onServiceConnected()
  activeService=this
  serviceInfo=serviceInfo.apply { flags=flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
  Log.i(TAG,"Read-only multi-window diagnostics connected")
 }
 private fun armDump():Boolean {
  if(targetPackages.isEmpty())return false
  latestDump=null;latestCaptureStatus=CaptureStatus.ARMED;retry.reset();session.arm();return true
 }
 override fun onAccessibilityEvent(event:AccessibilityEvent?) {
  if(event==null || !session.beginAttempt())return
  val targets=targetPackages
  val eventPkg=event.packageName?.toString()?:return
  if(eventPkg !in targets)return
  if(event.eventType!=AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
     event.eventType!=AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
     event.eventType!=AccessibilityEvent.TYPE_WINDOWS_CHANGED)return
  captureInteractiveWindows(targets)
 }
 private fun captureInteractiveWindows(targets:Set<String>) {
  val windows=try { getWindows() } catch(error:Exception) {
   recordUnavailable("window_enumeration_exception");return
  }
  if(windows.isNullOrEmpty()) {
   recordUnavailable("interactive_window_list_empty_or_unavailable");return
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
    minimumTargetWindowsForCompleteCoverage=2,
    acquireRoot={ descriptor ->
     owned.firstOrNull { it.id==descriptor.id }?.root
    },
    packageName={ root -> root.packageName?.toString() },
    dump={ pkg,root -> AccessibilityTreeDumper.dump(pkg,root) },
    recycle={ root -> root.recycle() }
   )
   if(result.retryRequired) {
    recordUnavailable("snapshot_has_unknown_or_no_validated_target_identity",result)
    return
   }
   latestDump=renderResult(result)
   session.finish(latestDump,result.status==CoverageStatus.COMPLETE)
   latestCaptureStatus=when(result.status) {
    CoverageStatus.COMPLETE -> CaptureStatus.CAPTURED
    CoverageStatus.PARTIAL -> CaptureStatus.PARTIAL_COVERAGE
    CoverageStatus.UNAVAILABLE -> CaptureStatus.WAITING_FOR_ROOT
    CoverageStatus.FAILED -> CaptureStatus.FAILED_CAPTURE
   }
   if(result.status==CoverageStatus.FAILED) { session.fail();latestDump=null }
  } catch(error:Exception) {
   session.fail();latestDump=null;latestCaptureStatus=CaptureStatus.FAILED_CAPTURE
   Log.e(TAG,"Multi-window diagnostic capture failed",error)
  } finally {
   CaptureResourceCleanup.recycleAll(owned) { it.recycle() }
  }
 }
 private fun renderResult(result:MultiWindowCaptureResult)=buildString {
  appendLine("HOOKER_MULTI_WINDOW_BEGIN")
  appendLine("coverage=${result.status}")
  appendLine("discoveredWindows=${result.discoveredWindows}")
  appendLine("uniqueWindows=${result.uniqueWindows}")
  appendLine("targetWindows=${result.targetWindows}")
  appendLine("capturedWindows=${result.capturedWindows}")
  result.records.forEach { record ->
   appendLine("WINDOW id=${record.windowId} type=${record.windowType} bounds=${record.bounds} package=${record.packageName} status=${record.status}")
   record.dump?.let(::append)
  }
  appendLine("HOOKER_MULTI_WINDOW_END")
 }
 private fun recordUnavailable(reason:String,result:MultiWindowCaptureResult?=null) {
  val terminal=retry.recordFailure()
  if(terminal && result!=null && result.capturedWindows>0) {
   // After bounded retries, retain only the final attempt's validated target trees as PARTIAL.
   latestDump=renderResult(result.copy(status=CoverageStatus.PARTIAL,retryRequired=false))
   session.finish(latestDump,false)
   latestCaptureStatus=CaptureStatus.PARTIAL_COVERAGE
  } else {
   session.rootFailure(terminal)
   if(terminal) { latestDump=null;latestCaptureStatus=CaptureStatus.FAILED_ROOT_VALIDATION }
   else latestCaptureStatus=CaptureStatus.WAITING_FOR_ROOT
  }
  Log.w(TAG,"Multi-window capture unavailable: $reason attempt=${retry.attemptCount}/$MAX_ROOT_ATTEMPTS")
 }
 override fun onInterrupt(){
  if(session.armed){session.interrupt();retry.reset();latestDump=null;latestCaptureStatus=CaptureStatus.FAILED_SERVICE_INTERRUPTED}
  Log.w(TAG,"Accessibility service interrupted")
 }
 override fun onDestroy(){
  if(activeService===this){
   if(session.armed){session.destroy();latestDump=null;latestCaptureStatus=CaptureStatus.FAILED_SERVICE_STOPPED}
   activeService=null
  }
  session.destroy()
  super.onDestroy()
 }
}
