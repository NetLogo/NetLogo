// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.window

import org.nlogo.api.{ CompilerServices, ExtensionManager }
import org.nlogo.core.LocaleContext
import org.nlogo.editor.Colorizer
import org.nlogo.swing.{ AutomationUtils, BoxAlign, BoxRow }

class SwitchEditPanel(target: SwitchWidget, compiler: CompilerServices, colorizer: Colorizer,
                      extensionManager: ExtensionManager)
  extends WidgetEditPanel(target) {

  private val name =
    new IdentifierEditor(
      PropertyAccessor(
        target,
        loc"Global Variable",
        () => target.nameWrapper,
        name => target.setNameWrapper(name.getOrElse("")),
        () => apply()),
      compiler, extensionManager)

  private val oldSize =
    new BooleanEditor(
      PropertyAccessor(
        target,
        loc"Use old sizing",
        () => target.oldSize,
        _.foreach(target.oldSize),
        () => apply()))

  private val disableWhen =
    new ReporterLineEditor(
      new PropertyAccessor(
        target,
        loc"Disable when",
        () => target.getDisableWhen,
        _.foreach(target.setDisableWhen),
        () => apply()),
      compiler, colorizer, true, () => target.getDisablingError)

  private val disableWhenLabeled =
    new LabeledEditor(disableWhen, loc"Disable interaction with the widget when this reporter is true")

  add(name)
  add(new BoxRow(oldSize, BoxAlign.Start))
  add(new BoxRow(disableWhen, BoxAlign.Start))

  override def propertyEditors: Seq[PropertyEditor[?]] =
    Seq(name, oldSize, disableWhen)

  override def syncExtraComponents(): Unit = {
    disableWhenLabeled.syncTheme()
  }

  override def requestFocus(): Unit = {
    name.requestFocus()
  }

  override def autoFill(): Boolean =
    AutomationUtils.sendChars(name, s"test-${System.currentTimeMillis}")
}
