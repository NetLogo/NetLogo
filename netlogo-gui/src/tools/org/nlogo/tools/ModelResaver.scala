package org.nlogo.tools

import java.net.URI
import java.nio.file.{ Files, FileVisitor, FileVisitResult, Path, Paths }

import scala.util.{ Failure, Success }

import org.nlogo.core.{ Femto, FrontEndInterface, LiteralParser, Model }
import org.nlogo.api.{ NetLogoLegacyDialect, NetLogoThreeDDialect, Version }
import org.nlogo.workspace.{ OpenModel, OpenModelFromURI, SaveModel },
  OpenModel.{ Controller => OpenModelController },
  SaveModel.{ Controller => SaveModelController }
import org.nlogo.fileformat.{ FailedConversionResult, FileFormat, NLogoFormat }
import org.nlogo.workspace.ModelsLibrary.modelsRoot
import org.nlogo.headless.HeadlessWorkspace
import org.nlogo.sdm.SDMAutoConvertable
import org.nlogo.sdm.gui.NLogoGuiSDMFormat

/**
 *
 * The original motivation for that was that the version number saved in the model file
 * appears on the Modeling Commons website and it looked weird to have most model from
 * the NetLogo Model Library appear to have been saved with various older earlier versions
 * of NetLogo. Ideally, this script should be run before every release.
 *
 * This script opens and saves all models in the library, excluding 3D and HubNet models.
 * (3D and HubNet are excluded because they are not on the Modeling Commons, but if someone
 * wants to bother adding support for those models in this script, it would be a good thing.)
 *
 * The script fires up the NetLogo GUI because headless NetLogo has no saving facility.
 *
 * Nicolas 2012-10-31
 *
 * Moved to org.nlogo.tools, NP 2013-08-07
 * Copied to org.nlogo.models in the models repository so it can be used outside
 * of the NetLogo repo. -Jeremy B September 2023
 *
 */

 /**
 *
 * Addendum: All models in the library are now supported. (Isaac B 2/2/25)
 *
 */

object ModelResaver {
  def main(args: Array[String]): Unit = {
    if (args.length > 0) resaveModels(args.toSeq)
    else                 resaveAllModels()
  }

  def resaveModels(paths: Seq[String]): Unit = {
    val modelPaths = paths.map((s: String) => Paths.get(s))
    System.setProperty("java.awt.headless", "true")
    modelPaths.foreach(p => resaveModel(p))
    Version.set3D(true)
    modelPaths.foreach(p => resaveModel(p))
    Version.set3D(false)
  }

  def resaveAllModels(): Unit = {
    traverseModels(Paths.get(modelsRoot), resaveModel)
    Version.set3D(true)
    traverseModels(Paths.get(modelsRoot), resaveModel)
    Version.set3D(false)
  }

  lazy val literalParser =
    Femto.scalaSingleton[LiteralParser]("org.nlogo.parse.CompilerUtilities")

  private val frontEnd = Femto.scalaSingleton[FrontEndInterface]("org.nlogo.parse.FrontEnd")

  def resaveModel(modelPath: Path): Unit = {
    val ws = HeadlessWorkspace.newInstance
    try {
      val converter =
        FileFormat.converter(ws.getExtensionManager, ws.getLibraryManager, ws.getCompilationEnvironment,
          literalParser, FileFormat.defaultAutoConvertables :+ SDMAutoConvertable)
      val modelLoader =
        FileFormat.standardAnyLoader(false, ws.compiler.utilities)
          .addSerializer[Array[String], NLogoFormat](new NLogoGuiSDMFormat())
      val controller = new ResaveController(modelPath.toUri)
      val dialect =
        if (Version.is3D) NetLogoThreeDDialect
        else NetLogoLegacyDialect
      OpenModelFromURI(modelPath.toUri, controller, modelLoader, converter(dialect), Version).foreach { model =>
        val modelWithExts: Model = model.copy(extensions = frontEnd.findExtensions(model.code))

        SaveModel(modelWithExts, modelLoader, controller, ws, Version).map(_.apply()) match {
          case Some(Success(u)) =>
            println("resaved: " + u)

            if (u != modelPath.toUri)
              Files.delete(modelPath)
          case Some(Failure(e)) => println("errored resaving: " + modelPath.toString + " " + e.toString)
          case None => println("failed to resave: " + modelPath.toString)
        }
      }
    } finally {
      ws.dispose()
    }
  }

  def traverseModels(modelRoot: Path, resave: Path => Unit): Unit = {
    Files.walkFileTree(modelRoot, new java.util.HashSet(), Int.MaxValue, new ResaveVisitor(resave))
  }

  class ResaveVisitor(resave: Path => Unit) extends FileVisitor[Path] {
    import java.nio.file.attribute.BasicFileAttributes

    val excludeFolders = Seq("BIN", "PROJECT", "SRC")

    def postVisitDirectory(path: Path, error: java.io.IOException): FileVisitResult = {
      if (error != null) throw error
      FileVisitResult.CONTINUE
    }

    def preVisitDirectory(path: Path, attrs: BasicFileAttributes): FileVisitResult = {
      val dirName = path.getFileName.toString
      if (excludeFolders.contains(dirName.toUpperCase))
        FileVisitResult.SKIP_SUBTREE
      else
        FileVisitResult.CONTINUE
    }

    def visitFile(path: Path, attrs: BasicFileAttributes): FileVisitResult = {
      val name = path.getFileName.toString
      if (Version.is3D && name.endsWith(".nlogox3d"))
        resave(path)
      else if (!Version.is3D && name.endsWith(".nlogox"))
        resave(path)
      FileVisitResult.CONTINUE
    }

    def visitFileFailed(path: Path, error: java.io.IOException): FileVisitResult = {
      throw error
      FileVisitResult.TERMINATE
    }
  }

  class ResaveController(path: URI) extends OpenModelController with SaveModelController {
    // SaveModelController
    def chooseFilePath(modelType: org.nlogo.api.ModelType): Option[java.net.URI] = {
      Some(path)
    }
    def shouldSaveModelOfDifferingVersion(version: String): Boolean = true
    def warnInvalidFileFormat(format: String): Unit = {
      println("asked to save model in invalid format \"" + format + "\"")
    }

    // OpenModelController
    def errorOpeningURI(uri: java.net.URI,exception: Exception): Unit = {
      println("error opening model at: " + uri.toString + " - " + exception.toString)
    }
    def invalidModel(uri: java.net.URI): Unit = {
      println("invalid NetLogo model at: " + uri.toString)
    }
    def invalidModelVersion(uri: java.net.URI,version: String): Unit = {
      println("invalid Model version: \"" + version + "\" at: " + uri.toString)
    }
    def errorAutoconvertingModel(res: FailedConversionResult): Option[Model] = {
      println("Autoconversion failed for model at: " + path)
      println("errors:")
      res.errors.foreach(_.errors.foreach { e =>
        println(e.getMessage)
        e.printStackTrace()
      })
      None
    }
    def shouldOpenModelOfDifferingArity(arity: Int,version: String): Boolean = false
    def shouldOpenModelOfLegacyVersion(version: String): Boolean = true
    def shouldOpenModelOfUnknownVersion(version: String): Boolean = false
  }
}
