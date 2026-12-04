// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.window

import java.awt.EventQueue
import java.lang.{ Double => JDouble }

import org.nlogo.agent.SliderConstraint
import org.nlogo.api.{ CompilerServices, ExtensionManager, MersenneTwisterFast }
import org.nlogo.core.{ Horizontal, LocaleContext, Slider => CoreSlider, Vertical, Widget => CoreWidget }
import org.nlogo.editor.Colorizer
import org.nlogo.window.Events.{ AddSliderConstraintEvent, AfterLoadEvent, InterfaceGlobalEvent, PeriodicUpdateEvent,
                                 WidgetErrorEvent }

class SliderWidget(eventOnReleaseOnly: Boolean, random: MersenneTwisterFast, compiler: CompilerServices,
                   colorizer: Colorizer, extensionManager: ExtensionManager, interactionManager: InteractionManager)
  extends MultiErrorWidget with AbstractSliderWidget with InterfaceGlobalWidget
  with DisablingWidget(interactionManager) with Editable with PeriodicUpdateEvent.Handler with AfterLoadEvent.Handler {

  def this(random: MersenneTwisterFast, compiler: CompilerServices, colorizer: Colorizer,
           extensionManager: ExtensionManager, interactionManager: InteractionManager) =
    this(false, random, compiler, colorizer, extensionManager, interactionManager)

  private var _minimumCode: String = "0"
  private var _maximumCode: String = "100"
  private var _incrementCode: String = "1"

  private var defaultValue = 1d

  def minimumCode: String = _minimumCode
  def setMinimumCode(s: String): Unit = {
    _minimumCode = s
    updateConstraints()
  }

  def maximumCode: String = _maximumCode
  def setMaximumCode(s: String): Unit = {
    _maximumCode = s
    updateConstraints()
  }

  def incrementCode: String = _incrementCode
  def setIncrementCode(s: String): Unit = {
    _incrementCode = s
    updateConstraints()
  }

  override def classDisplayName = loc"Slider"

  override def editPanel: EditPanel = new SliderEditPanel(this, compiler, colorizer, extensionManager)

  override def getEditable: Option[Editable] = Some(this)

  // VALUE RELATED METHODS
  def valueObject(): Object = super.value.asInstanceOf[AnyRef]

  override def setValue(v: Double): Unit = {
    if (!anyErrors && (v != value || v < minimum || v > effectiveMaximum)) {
      super.setValue(v)
      new InterfaceGlobalEvent(this, false, false, true, false).raise(this)
    }
  }

  def setValue(v: Double, buttonRelease: Boolean): Unit = {
    val valueChanged = v != value || v < minimum || v > effectiveMaximum
    if (valueChanged) {
      super.setValue(v)
      if (!eventOnReleaseOnly) new InterfaceGlobalEvent(this, false, false, true, buttonRelease).raise(this)
    }
    if (eventOnReleaseOnly && buttonRelease)
      new InterfaceGlobalEvent(this, false, false, valueChanged, buttonRelease).raise(this)
  }

  override def forceValue(v: Double): Unit = {
    super.forceValue(v)
    new InterfaceGlobalEvent(this, false, false, true, false).raise(this)
  }

  def valueObject(v: Object): Unit = {
    v match {
      case d: JDouble if d != value =>
        super.forceValue(d)

      case _ =>
    }
  }

  // NAME RELATED METHODS
  private var nameChanged: Boolean = false

  def setNameWrapper(n: String): Unit = {
    nameChanged = !n.equals(name) || nameChanged
    setName(n, false)
  }

  override def setVarName(n: String): Unit = {
    setName(n, true)
  }

  private def setName(name: String, sendEvent: Boolean): Unit = {
    super.setVarName(name)
    if (sendEvent) new InterfaceGlobalEvent(this, true, false, false, false).raise(this)
  }

  // EDITING, CONSTRAINTS, AND ERROR HANDLING
  override def editFinished(): Boolean = {
    super.editFinished()
    removeConstraintErrors()
    setName(name, nameChanged)
    nameChanged = false
    updateConstraints()
    forceValue(StrictMath.min(StrictMath.max(value, minimum), maximum))
    true
  }

  override def setSliderConstraint(con: SliderConstraint): Boolean = {
    if (!anyErrors && super.setSliderConstraint(con)) {
      revalidate()
      repaint()
      true
    } else {
      false
    }
  }

  override def updateConstraints(): Unit = {
    new AddSliderConstraintEvent(this, name, minimumCode, maximumCode, incrementCode, defaultValue).raise(this)
  }

  def removeConstraintErrors(): Unit = {
    error(SliderConstraint.Min.fieldName, None)
    error(SliderConstraint.Max.fieldName, None)
    error(SliderConstraint.Inc.fieldName, None)

    new WidgetErrorEvent(this, None).raise(this)
  }

  override def setDisablingError(error: Option[Exception]): Unit = {
    EventQueue.invokeLater(() => {
      this.error(DisablingWidget.ErrorKey, error)
    })
  }

  override def errorString: Option[String] = {
    // if everything can be parsed as a number, might as well check that the range is valid
    // otherwise, it's probably code, so ignore it and let the compiler figure it out
    // (Isaac B 2/11/25)
    try {
      if (checkRecursive(compiler, minimumCode, name) ||
          checkRecursive(compiler, maximumCode, name) ||
          checkRecursive(compiler, incrementCode, name)) {
        return Some(loc"Widget cannot reference itself")
      } else if (minimumCode.toDouble >= maximumCode.toDouble) {
        return Some(loc"Maximum must be strictly greater than Minimum")
      } else if (incrementCode.toDouble > maximumCode.toDouble - minimumCode.toDouble) {
        return Some(loc"Increment cannot be greater than the difference of Maximum and Minimum")
      }
    } catch {
      case e: NumberFormatException =>
    }

    None
  }

  // EVENT HANDLING
  def handle(e: AfterLoadEvent): Unit = {
    updateConstraints()
    forceValue(defaultValue)
  }

  def handle(e: PeriodicUpdateEvent): Unit = {
    new InterfaceGlobalEvent(this, false, true, false, false).raise(this)
    if (!anyErrors) this.setSliderConstraint(constraint)
  }

  // LOADING AND SAVING

  override def load(model: CoreWidget): Unit = {
    model match {
      case s: CoreSlider =>
        val min: String = s.min
        val max: String = s.max
        val v = s.default
        val inc: String = s.step

        setUnits(s.units.optionToPotentiallyEmptyString)
        setVertical(s.direction == Vertical)

        setVarName(s.display.optionToPotentiallyEmptyString)
        setMinimumCode(min)
        setMaximumCode(max)
        // i think this next line is here because of some weird bounds checking
        // it needs to be tested more and maybe we can get rid of it. JC - 9/23/10
        setMinimumCode(min)
        setIncrementCode(inc)
        defaultValue = v
        oldSize(s.oldSize)
        setSize(s.width, s.height)

      case _ =>
    }
  }

  override def model: CoreWidget = {
    val savedName = name.potentiallyEmptyStringToOption
    val savedUnits = units.potentiallyEmptyStringToOption
    val dir = if (vertical) Vertical else Horizontal
    val b = unzoomedBounds
    CoreSlider(display = savedName,
      x = b.x, y = b.y, width = b.width, height = b.height,
      oldSize = _oldSize,
      variable = savedName, min = minimumCode, max = maximumCode,
      default = value, step = incrementCode,
      units = savedUnits, direction = dir)
  }
}
