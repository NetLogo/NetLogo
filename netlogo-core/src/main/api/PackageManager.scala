// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.api

import java.nio.file.{ Path, Paths }

object PackageManager {

  def localPackagesPath: Path =
    Paths.get(System.getProperty("user.home"), "Documents", "NetLogo", "packages")

  def remotePackagesPath: Path =
    FileIO.perUserExtensionDir("packages")

}
