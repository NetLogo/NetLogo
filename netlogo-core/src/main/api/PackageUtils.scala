// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.api

import java.io.File

import scala.util.matching.Regex

object PackageUtils {
  private val dirRegex: Regex = """(.+)-(\d+\.\d+\.\d+)""".r
  private val depsRegex: Regex = """\s*dependencies\s*=\s*(.+)""".r

  def packageMatches(dir: File, name: String, spec: Option[DepSpec]): Boolean = {
    dir.getName match {
      case dirRegex(dirName, version) if dirName.toLowerCase == name &&
                                         spec.forall(dep => VersionSpec.parse(version).exists(dep.isValid)) =>
        true

      case _ =>
        false
    }
  }

  def versionSpec(dir: File): Option[VersionSpec] = {
    dir.getName match {
      case dirRegex(_, version) =>
        VersionSpec.parse(version)

      case _ =>
        None
    }
  }

  def createSpec(name: String): Option[PackageSpec] = {
    name match {
      case dirRegex(name, version) =>
        VersionSpec.parse(version).map(PackageSpec(name.toLowerCase, _)(Seq()))

      case _ =>
        None
    }
  }

  def createSpec(dir: File): Option[PackageSpec] =
    createSpec(dir.getName)

  def readDeps(contents: String): Seq[DepSpec] = {
    contents.split("\r?\n").collectFirst {
      case depsRegex(deps) =>
        deps.split(',').flatMap(DepSpec.parse).toSeq
    }.getOrElse(Seq())
  }
}

case class VersionComp(text: String, op: (VersionSpec, VersionSpec) => Boolean)

object VersionComp {
  def parse(text: String): VersionComp = {
    text match {
      case "<" => VersionComp(text, _ < _)
      case "<=" => VersionComp(text, _ <= _)
      case "==" => VersionComp(text, _ == _)
      case ">=" => VersionComp(text, _ >= _)
      case ">" => VersionComp(text, _ > _)
    }
  }
}

case class VersionSpec(major: Int, minor: Int, patch: Int) extends Ordered[VersionSpec] {
  override def toString: String =
    s"$major.$minor.$patch"

  override def compare(other: VersionSpec): Int = {
    val one = major.compare(other.major)

    if (one == 0) {
      val two = minor.compare(other.minor)

      if (two == 0) {
        patch.compare(other.patch)
      } else {
        two
      }
    } else {
      one
    }
  }
}

object VersionSpec {
  private val versionRegex: Regex = """(\d+?)(?:.(\d+?))?(?:.(\d+?))?""".r

  def parse(text: String): Option[VersionSpec] = {
    text match {
      case versionRegex(major, minor, patch) =>
        Some(VersionSpec(major.toInt, Option(minor).fold(0)(_.toInt), Option(patch).fold(0)(_.toInt)))

      case _ =>
        None
    }
  }
}

case class DepSpec(name: String, comp: VersionComp, version: VersionSpec) {
  def isValid(version: VersionSpec): Boolean =
    comp.op(version, this.version)
}

object DepSpec {
  private val depRegex: Regex = """\s*"(.+?)"\s*(<=|<|==|>=|>)\s*(.+?)\s*""".r

  def parse(text: String): Option[DepSpec] = {
    text match {
      case depRegex(name, compStr, versionStr) =>
        VersionSpec.parse(versionStr).map(DepSpec(name, VersionComp.parse(compStr), _))

      case _ =>
        None
    }
  }
}

case class PackageSpec(name: String, version: VersionSpec)(val dependencies: Seq[DepSpec]) {
  override def toString: String =
    s"$name-$version"
}

case class PackageDepException(parent: String, parentVersion: String, child: String, childVersion: String)
  extends Exception
