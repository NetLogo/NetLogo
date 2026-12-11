// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.app

import java.awt.Desktop
import java.awt.desktop.{ AboutHandler, AboutEvent, OpenFilesEvent, OpenFilesHandler, OpenURIEvent, OpenURIHandler,
                          PreferencesEvent, PreferencesHandler, QuitEvent, QuitHandler, QuitResponse }

import org.nlogo.util.{ AppHandler, Application }

class MacHandler extends AppHandler {
  private var app: Option[Application] = None
  private var actions = Seq[Application => Unit]()

  locally {
    val application: Desktop = Desktop.getDesktop

    application.setOpenFileHandler(new OpenFilesHandler {
      override def openFiles(e: OpenFilesEvent): Unit = {
        doAction(_.handleOpenPath(e.getFiles.get(0).getAbsolutePath))
      }
    })

    application.setOpenURIHandler(new OpenURIHandler {
      override def openURI(e: OpenURIEvent): Unit = {
        doAction(_.handleLinkAction(e.getURI.toString))
      }
    })

    application.setPreferencesHandler(new PreferencesHandler {
      override def handlePreferences(e: PreferencesEvent): Unit = {
        app.foreach(_.handleShowPreferences())
      }
    })

    application.setAboutHandler(new AboutHandler {
      override def handleAbout(e: AboutEvent): Unit = {
        app.foreach(_.handleShowAbout())
      }
    })

    application.setQuitHandler(new QuitHandler {
      override def handleQuitRequestWith(e: QuitEvent, response: QuitResponse): Unit = {
        app.foreach(_.handleQuit())
      }
    })
  }

  override def ready(app: Application): Unit = {
    this.app = Option(app)

    actions.foreach(_(app))
  }

  private def doAction(action: Application => Unit): Unit = {
    app match {
      case Some(instance) =>
        action(instance)

      case _ =>
        actions = actions :+ action
    }
  }
}
