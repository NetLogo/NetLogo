// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.swing

import java.awt.{ Dimension, EventQueue, Frame, Graphics }
import java.awt.event.{ WindowAdapter, WindowEvent }
import javax.swing.{ JDialog, JLabel, JPanel, WindowConstants }

import org.nlogo.core.LocaleContext
import org.nlogo.theme.{ InterfaceColors, ThemeSync }

import scala.concurrent.{ ExecutionContext, Future }

import Implicits.thunk2action

class ProgressDialog(parent: Frame, title: String, message: String, tracker: ProgressTracker)
  extends JDialog(parent, title, true) with ZoomableWindow(Option(parent)) with ThemeSync
  with ProgressTracker.Listener {

  private val messageLabel = new JLabel(message) with Zoomable

  private val progress = new ProgressBar

  private val cancelButton = new DialogButton(true, loc"Cancel", () => tracker.cancel())

  setContentPane(new BoxColumn(Seq(
    new BoxRow(messageLabel, BoxAlign.Center),
    new BoxRow(progress, BoxAlign.Center),
    new BoxRow(cancelButton, BoxAlign.Center)
  ), 12) {
    setOpaque(true)
    setBorder(new ZoomableBorder(12, 12, 12, 12))
  })

  setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE)

  addWindowListener(new WindowAdapter {
    override def windowClosing(e: WindowEvent): Unit = {
      tracker.cancel()
    }
  })

  Utils.addEscKeyAction(this, () => tracker.cancel())

  pack()

  Positioning.center(this, parent)

  syncTheme()

  EventQueue.invokeLater(() => {
    tracker.addListener(this)
    tracker.start()
  })

  setVisible(true)

  override def setProgress(progress: Float): Unit = {
    EventQueue.invokeLater(() => {
      this.progress.setProgress(progress)

      if (progress >= 1)
        setVisible(false)
    })
  }

  override def cancel(): Unit = {
    EventQueue.invokeLater(() => {
      setVisible(false)
    })
  }

  override def syncTheme(): Unit = {
    getContentPane.setBackground(InterfaceColors.dialogBackground())

    messageLabel.setForeground(InterfaceColors.dialogText())

    cancelButton.syncTheme()
  }
}

class ProgressBar extends JPanel with Transparent with PreferredSize with Zoomable {
  private var progress = 0f

  def setProgress(progress: Float): Unit = {
    this.progress = progress

    revalidate()
    repaint()
  }

  override def getPreferredSize: Dimension =
    new Dimension(zoom(150), zoom(6))

  override def paintComponent(g: Graphics): Unit = {
    val g2d = Utils.initGraphics2D(g)

    g2d.setColor(InterfaceColors.progressBackground())
    g2d.fillRoundRect(0, 0, getWidth, getHeight, getHeight, getHeight)
    g2d.setColor(InterfaceColors.progressForeground())
    g2d.fillRoundRect(0, 0, (getWidth * progress).toInt, getHeight, getHeight, getHeight)
  }
}

object ProgressTracker {
  trait Listener {
    def setProgress(progress: Float): Unit
    def cancel(): Unit
  }

  case object CanceledException extends Exception
}

class ProgressTracker(work: ProgressTracker => Unit, recover: () => Unit) {
  import ProgressTracker._

  private var listeners = Set[Listener]()
  private var requestCancel = false

  def addListener(listener: Listener): Unit = synchronized {
    listeners += listener
  }

  def start(): Unit = synchronized {
    implicit val ec: ExecutionContext = ExecutionContext.global

    Future {
      work(this)
    }.recover {
      case ex =>
        recover()

        if (ex != CanceledException)
          cancel()
    }
  }

  def setProgress(progress: Float): Unit = synchronized {
    listeners.foreach(_.setProgress(progress))
  }

  def cancel(): Unit = synchronized {
    if (!requestCancel) {
      requestCancel = true

      listeners.foreach(_.cancel())
    }
  }

  def canceled: Boolean = synchronized {
    requestCancel
  }
}
