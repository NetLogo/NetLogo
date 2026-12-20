// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.core

import java.net.{ URI, URL }

import scala.util.matching.Regex

import LibraryStatus.{ CanInstall, CanUpdate, UpToDate }

trait LibraryManager {
  def installExtension(info: ExtensionInfo): Unit
  def lookupExtension(name: String, version: String): Option[ExtensionInfo]
  def installPackage(info: PackageInfo): Unit
  def reloadMetadata(): Unit
}

class DummyLibraryManager extends LibraryManager {
  def installExtension(info: ExtensionInfo): Unit = {}
  def lookupExtension(name: String, version: String): Option[ExtensionInfo] = None
  def installPackage(info: PackageInfo): Unit = {}
  def reloadMetadata(): Unit = {}
}

object LibraryInfo {
  def isAvailableNewer(available: String, installed: String): Boolean = {
    // this works for most basic scenarios, like: "" > "-beta1", "-beta2" > "-beta1", etc.
    // it might break on some edge cases, but our versions so far have been pretty simple.
    // -Jeremy B November 2020
    def numericVersion(major: Int, minor: Int, patch: Int): Int =
      1000000 * major + 10000 * minor + 100 * patch

    val (availableMajor, availableMinor, availablePatch, availableExtra) = parseVersion(available)
    val (installedMajor, installedMinor, installedPatch, installedExtra) = parseVersion(installed)

    val availableNumeric = numericVersion(availableMajor, availableMinor, availablePatch)
    val installedNumeric = numericVersion(installedMajor, installedMinor, installedPatch)

    availableNumeric > installedNumeric || (availableNumeric == installedNumeric && availableExtra > installedExtra)
  }

  def parseVersion(version: String): (Int, Int, Int, String) = {
    val versionRegex = new Regex("(\\d+)\\.(\\d+)(?:\\.(\\d+))?(.*)?")
    version match {
      case versionRegex(major, minor, patch, extra) =>
        (major.toInt, minor.toInt, Option(patch).map(_.toInt).getOrElse(0), Option(extra).getOrElse(""))
      case _ => throw new IllegalStateException
    }
  }
}

sealed abstract trait LibraryInfo {
  val name: String
  val displayName: String
  val shortDesc: String
  val uploadTime: Long
  val isExtension: Boolean

  def status: LibraryStatus
}

case class ExtensionInfo(
  displayName: String,
  name: String,
  shortDesc: String,
  longDescription: String,
  version: String,
  homepage: URL,
  bundled: Boolean,
  installedVersionOpt: Option[String],
  minNetLogoVersion: Option[String],
  rootURL: URL,
  uploadTime: Long
) extends LibraryInfo {

  override val isExtension = true

  override def status: LibraryStatus =
    installedVersionOpt.map {
      installed =>
        if (LibraryInfo.isAvailableNewer(version, installed))
          CanUpdate
        else
          UpToDate
    }.getOrElse(CanInstall)

  def isVersionRequirementMet(currentVersion: String): Boolean =
    minNetLogoVersion.map( (v) =>
      VersionUtils.isNetLogoVersionString(v) && (VersionUtils.numericValue(currentVersion) >= VersionUtils.numericValue(v))
    ).getOrElse(true)

  val downloadURL: URL = URI.create(s"$rootURL/extensions/$name-$version.zip").toURL

  // We override `equals`, because we don't want to compare URLs directly. Checking equality
  // for URLs (which is what the case class would do otherwise), results in
  // network operations for checking whether the two hosts resolve to the same IP.
  // (See javadoc for java.net.URL#equals; Java 8)
  override def equals(that: Any) = that match {
    case l: LibraryInfo => toString == l.toString
    case _ => false
  }

}

case class PackageInfo(name: String, displayName: String, version: String, shortDesc: String, uploadTime: Long)
  extends LibraryInfo {

  override val isExtension = false
  override val status: LibraryStatus = LibraryStatus.UpToDate
}

case class PackageDetails(longDesc: String, homepage: Option[URL], license: String, bundleURL: URL,
                          dependencies: Map[String, String])

sealed trait LibraryStatus

object LibraryStatus {
  case object CanInstall extends LibraryStatus
  case object CanUpdate  extends LibraryStatus
  case object UpToDate   extends LibraryStatus
}
