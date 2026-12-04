// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.window

import java.lang.{ Boolean => JBoolean }

import org.nlogo.api.{ Dump, InteractionManagerInterface, LogoThunkFactory, ReporterLogoThunk }
import org.nlogo.core.{ CompilerException, LocaleContext }

import scala.util.{ Failure, Success }

class InteractionManager(factory: LogoThunkFactory) extends InteractionManagerInterface {
  private var thunks = Map[DisablingWidget, ReporterLogoThunk]()

  def addWidget(widget: DisablingWidget): Unit = {
    try {
      thunks += ((widget, factory.makeReporterThunk(widget.getDisableWhen, "Widget Disable When")))
    } catch {
      case ex: CompilerException =>
        widget.setDisabled(false)
        widget.setDisablingError(Option(ex))

        thunks -= widget
    }
  }

  def removeWidget(widget: DisablingWidget): Unit = {
    widget.setDisabled(false)
    widget.setDisablingError(None)

    thunks -= widget
  }

  override def update(): Unit = {
    thunks.foreach { (widget, thunk) =>
      thunk.call() match {
        case Success(b: JBoolean) =>
          widget.setDisabled(b)
          widget.setDisablingError(None)

        case Success(result) =>
          widget.setDisabled(false)
          widget.setDisablingError(Some(new RuntimeException(
            loc"Expected a boolean, but received ${Dump.logoObject(result)}")))

        case Failure(ex: Exception) =>
          widget.setDisabled(false)
          widget.setDisablingError(Option(ex))

        // most likely the user halted, which shouldn't change the disabled state of the widget (Isaac B 12/4/26)
        case Failure(_) =>
      }
    }
  }
}
