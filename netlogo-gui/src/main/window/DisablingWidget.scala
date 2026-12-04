// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.window

import java.awt.{ Component, Container }

object DisablingWidget {
  val ErrorKey = "disableWhen"
}

trait DisablingWidget(interactionManager: InteractionManager) extends Component {
  private var disableWhen = ""

  def getDisableWhen: String =
    disableWhen

  def setDisableWhen(code: String): Unit = {
    disableWhen = code.trim

    if (disableWhen.nonEmpty) {
      interactionManager.addWidget(this)
    } else {
      interactionManager.removeWidget(this)
    }
  }

  def setDisabled(disabled: Boolean): Unit = {
    if (isEnabled == disabled) {
      disableAll(this, disabled)

      repaint()
    }
  }

  def setDisablingError(error: Option[Exception]): Unit

  override def removeNotify(): Unit = {
    interactionManager.removeWidget(this)

    super.removeNotify()
  }

  private def disableAll(component: Component, disabled: Boolean): Unit = {
    component.setEnabled(!disabled)

    component match {
      case container: Container =>
        container.getComponents.foreach(disableAll(_, disabled))

      case _ =>
    }
  }
}
