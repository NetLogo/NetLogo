// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.api

import java.io.File

import org.nlogo.core.LibraryInfo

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

  def createSpec(info: LibraryInfo): Option[PackageSpec] = {
    val dependencies: Seq[DepSpec] = info.dependencies.flatMap(DepSpec.parse)

    VersionSpec.parse(info.version).map(PackageSpec(info.codeName.toLowerCase, _)(dependencies))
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

  // this is the entry point for package dependency resolution. it operates exclusively on the abstract data structures
  // defined in this file, so it can be used regardless of whether or not a file system is present, as long as the
  // inputs to this entry point are accurate for the intended context. no `package.ini` files are read during this
  // search. (Isaac B 12/2/26)
  def findDeps(spec: PackageSpec, installed: Seq[PackageSpec], available: Seq[PackageSpec]): Set[PackageSpec] = {
    spec.dependencies.foldLeft(Set[PackageSpec]()) {
      case (deps, DepSpec(name, comp, version)) =>
        val valid: Seq[PackageSpec] = available.filter(spec => spec.name == name && comp.op(spec.version, version))

        if (valid.isEmpty)
          throw PackageDepException(spec.name, spec.version.toString, name, version.toString)

        val latest: PackageSpec = valid.maxBy(_.version)

        if (installed.contains(latest)) {
          deps
        } else {
          deps + latest ++ findDeps(latest, installed, available)
        }
    }
  }
}

case class VersionComp(op: (VersionSpec, VersionSpec) => Boolean)

object VersionComp {
  def parse(text: String): VersionComp = {
    text match {
      case "<" => VersionComp(_ < _)
      case "<=" => VersionComp(_ <= _)
      case "==" => VersionComp(_ == _)
      case ">=" => VersionComp(_ >= _)
      case ">" => VersionComp(_ > _)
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
        Some(DepSpec(name, VersionComp.parse(compStr), VersionSpec.parse(versionStr).getOrElse {
          throw PackageVersionException(name, versionStr)
        }))

      case _ =>
        None
    }
  }
}

case class PackageSpec(name: String, version: VersionSpec)(val dependencies: Seq[DepSpec]) {
  override def toString: String =
    s"$name-$version"
}

case class PackageVersionException(name: String, version: String) extends Exception

case class PackageDepException(parent: String, parentVersion: String, child: String, childVersion: String)
  extends Exception
