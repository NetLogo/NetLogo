// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.core

import scala.util.{ Failure, Try }

case class ResolvedModule(prefix: String, path: String, paths: Seq[String], versioned: Boolean)

trait CompilationEnvironment {
  def profilingEnabled: Boolean
  def resolvePath(path: String): String
  def resolveModulePath(currentFile:Option[String], pathComponents: Seq[String], save: Boolean): Try[ResolvedModule]
  def exists(path: String): Boolean
  def getSource(filename: String): String
}

class DummyCompilationEnvironment extends CompilationEnvironment {
  def profilingEnabled = false
  def resolvePath(filename: String): String = filename
  def resolveModulePath(currentFile: Option[String], modulePath: Seq[String], save: Boolean) = Failure(new Exception)
  def exists(filename: String): Boolean = false
  def getSource(filename: String): String =
    if (filename == "aggregate") "" else throw new UnsupportedOperationException
}
