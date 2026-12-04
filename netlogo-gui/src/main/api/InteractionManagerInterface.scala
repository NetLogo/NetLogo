// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.api

trait InteractionManagerInterface {
  def update(): Unit
}

class DummyInteractionManager extends InteractionManagerInterface {
  override def update(): Unit = {}
}
