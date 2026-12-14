package com.hooker

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo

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
 override fun onServiceConnected(){super.onServiceConnected();activeService=this;serviceInfo=serviceInfo.apply{flags=flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS};Log.i(TAG,"Read-only multi-window diagnostics connected")}
 private fun armDump():Boolean {
  if(targetPackages.isEmpty())return false
  latestDump=null;latestCaptureStatus=CaptureStatus.ARMED;retry.reset();session.arm();return true
 }
 override fun onAccessibilityEvent(event:AccessibilityEvent?) {
  if(!session.beginAttempt()||event==null)return
  val eventPkg=event.packageName?.toString()?:return
  val targets=targetPackages
  if(eventPkg !in targets)return
  if(event.eventType!=AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
     event.eventType!=AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
     event.eventType!=AccessibilityEvent.TYPE_WINDOWS_CHANGED)return
  captureInteractiveWindows(targets)
 }
 private fun captureInteractiveWindows(targets:Set<String>) {
  val windows=try{getWindows()}catch(error:Exception){recordFailure("window_enumeration_exception");return}
  if(windows.isNullOrEmpty()){recordFailure("interactive_window_list_empty_or_unavailable");return}
  val descriptors=mutableListOf<WindowDescriptor>()
  val owned=windows.toList()
  try {
   for(w in owned){
    val bounds=Rect();w.getBoundsInScreen(bounds)
    descriptors+=WindowDescriptor(w.id,w.type,"[${bounds.left},${bounds.top},${bounds.right},${bounds.bottom}]",null)
   }
   val result=MultiWindowCaptureCoordinator.capture(descriptors,targets,2,
    root={ descriptor ->
     val w=owned.firstOrNull{it.id==descriptor.id} ?: return@capture null
     val node=w.root ?: return@capture null
     try { node.packageName?.toString() } finally { node.recycle() }
    },
    dump={ descriptor ->
     val w=owned.first{it.id==descriptor.id}
     val node=w.root ?: error("window_root_unavailable")
     try { AccessibilityTreeDumper.dump(node.packageName?.toString()?:error("missing_package"),node) }
     finally { node.recycle() }
    })
   latestDump=buildString {
    appendLine("HOOKER_MULTI_WINDOW_BEGIN")
    appendLine("coverage=${result.status}")
    appendLine("discoveredWindows=${result.discoveredWindows}")
    appendLine("uniqueWindows=${result.uniqueWindows}")
    appendLine("targetWindows=${result.targetWindows}")
    appendLine("capturedWindows=${result.capturedWindows}")
    result.records.forEach { r ->
     appendLine("WINDOW id=${r.windowId} type=${r.windowType} bounds=${r.bounds} package=${r.packageName} status=${r.status}")
     r.dump?.let(::append)
    }
    appendLine("HOOKER_MULTI_WINDOW_END")
   }
   session.finish(latestDump,result.status==CoverageStatus.COMPLETE)
   if(result.status==CoverageStatus.FAILED){session.fail();latestDump=null;latestCaptureStatus=CaptureStatus.FAILED_CAPTURE} else {latestCaptureStatus=if(result.status==CoverageStatus.COMPLETE) CaptureStatus.CAPTURED else CaptureStatus.PARTIAL_COVERAGE}
  } catch(error:Exception) {
   session.fail();latestDump=null;latestCaptureStatus=CaptureStatus.FAILED_CAPTURE
   Log.e(TAG,"Multi-window diagnostic capture failed",error)
  } finally { CaptureResourceCleanup.recycleAll(owned){it.recycle()} }
 }
 private fun recordFailure(reason:String) {
  val terminal=retry.recordFailure()
  session.rootFailure(terminal);if(terminal)latestCaptureStatus=CaptureStatus.FAILED_ROOT_VALIDATION
  else latestCaptureStatus=CaptureStatus.WAITING_FOR_ROOT
  Log.w(TAG,"Multi-window capture unavailable: $reason attempt=${retry.attemptCount}/$MAX_ROOT_ATTEMPTS")
 }
 override fun onInterrupt(){
  if(session.armed){session.interrupt();retry.reset();latestDump=null;latestCaptureStatus=CaptureStatus.FAILED_SERVICE_INTERRUPTED}
  Log.w(TAG,"Accessibility service interrupted")
 }
 override fun onDestroy(){
  if(activeService===this){if(session.armed){session.destroy();latestDump=null;latestCaptureStatus=CaptureStatus.FAILED_SERVICE_STOPPED};activeService=null}
  session.destroy();super.onDestroy()
 }
}
