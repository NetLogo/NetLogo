// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.util

import java.net.URI

// this is a dummy object used in App and hubnet client App as
// a stub alternative to the OS-Specific application handler
// passed in by the mac launcher
class AppHandler {
  def ready(app: Application): Unit = {}
}

trait Application {
  def handleOpenPath(path: String): Unit
  def handleLinkAction(uri: URI): Unit
  def handleShowPreferences(): Unit
  def handleShowAbout(): Unit
  def handleQuit(): Unit
}
