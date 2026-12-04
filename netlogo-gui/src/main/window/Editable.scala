// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.window

trait Editable {
  def helpLink: Option[(String, String)]
  def liveUpdate: Boolean = true
  def classDisplayName: String
  def editFinished(): Boolean

  def editPanel: EditPanel

  def anyErrors: Boolean
  def error(key: String): Option[Exception]
  def error(key: String, e: Option[Exception]): Unit
  def errorString: Option[String] = None

  // it's kind of lame to put this here but it'll require a bunch of changes all over the properties
  // package otherwise it seems not worth the effort ev 6/10/08
  def sourceOffset: Int
}

class DummyEditable extends Editable with DummyErrorHandler {
  def helpLink = None
  override def classDisplayName = ""
  override def editFinished() = true
  override def editPanel: EditPanel = null
  override def sourceOffset = 0
}

trait DummyErrorHandler {
  def error(key: String): Option[Exception] = None
  def error(key: String, e: Option[Exception]): Unit = {}
  def anyErrors = false
}

trait MultiErrorHandler {
  private val errors = scala.collection.mutable.Map[String, Exception]()
  def anyErrors: Boolean = errors.nonEmpty
  def error(key: String): Option[Exception] = Option(errors.get(key)).flatten
  def error(key: String, e: Option[Exception]): Unit = {
    e match {
      case Some(err) =>
        errors(key) = err

      case _ =>
        errors -= key
    }
  }
}

trait SingleErrorHandler {
  private var _error: Option[Exception] = None
  def anyErrors: Boolean = _error.isDefined
  def error(key: String): Option[Exception] = _error
  def error(key: String, e: Option[Exception]): Unit = { _error = e }
  def error(): Option[Exception] = _error
  def error(e: Option[Exception]): Unit = { _error = e }
}
