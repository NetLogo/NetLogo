// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.app

import java.awt.{ Component, Container, FileDialog => AWTFileDialog, Frame }
import java.awt.event.KeyEvent
import java.io.{ File, FileOutputStream, IOException }
import java.net.{ URI, URISyntaxException }
import java.nio.file.{ Files, Path, Paths }
import java.util.zip.{ ZipEntry, ZipOutputStream }

import scala.concurrent.{ ExecutionContext, Future }
import scala.util.{ Failure, Success, Try }

import org.nlogo.analytics.Analytics
import org.nlogo.core.{ BundledInclude, LocaleContext, Model }
import org.nlogo.api.{ AbstractModelLoader, Exceptions, FileIO, LibraryManager, ModelReader, ModelSaver, ModelType,
                       PackageManager, PackageVerifier, VerifyResult, Version },
  ModelReader.{ emptyModelPath, modelSuffix }
import org.nlogo.app.common.{ Actions, Dialogs, ExceptionCatchingAction, ModelConfig }, Actions.Ellipsis
import org.nlogo.app.codetab.TemporaryCodeTab
import org.nlogo.app.tools.{ ModelsLibraryDialog, NetLogoWebSaver }
import org.nlogo.awt.{ Hierarchy, UserCancelException }
import org.nlogo.fileformat.{ FailedConversionResult, SuccessfulConversion }
import org.nlogo.fileformat.FileFormat.ModelConversion
import org.nlogo.nvm.IncludeSource
import org.nlogo.swing.{ BrowserLauncher, FileDialog, ModalProgressTask, OptionPane, ProgressDialog, ProgressTracker,
                         UserAction }, UserAction.MenuAction
import org.nlogo.util.PathUtils
import org.nlogo.window.{ Events, FileController, GUIWorkspace, LabManagerInterface, ReconfigureWorkspaceUI },
                          Events.{ AboutToCloseFilesEvent, AboutToQuitEvent, AboutToSaveModelEvent, LoadModelEvent,
                                   LoadErrorEvent, ModelSavedEvent, OpenModelEvent }
import org.nlogo.workspace.{ AbstractWorkspaceScala, OpenModel, OpenModelFromURI, OpenModelFromSource, SaveModel,
                             SaveModelAs, WorkspaceFactory }

object FileManager {
  class NewAction(manager: FileManager, parent: Container)
  extends ExceptionCatchingAction(loc"New Model", parent)
  with MenuAction {
    category    = UserAction.FileCategory
    group       = UserAction.FileOpenGroup
    rank        = 1
    accelerator = UserAction.KeyBindings.keystroke('N', withMenu = true)
    mnemonic    = KeyEvent.VK_N

    @throws(classOf[UserCancelException])
    @throws(classOf[IOException])
    override def action(): Unit = {
      manager.aboutToCloseFiles()
      manager.newModel()
    }
  }

  class NewWindowAction(parent: Component)
    extends ExceptionCatchingAction(loc"New Window", parent) with MenuAction {

    category = UserAction.FileCategory
    group = UserAction.FileOpenGroup
    accelerator = UserAction.KeyBindings.keystroke('N', withMenu = true, withShift = true)
    mnemonic = 'D'
    rank = 1

    override def action(): Unit = {
      Future {
        App.createInstance(Array())
      }(using ExecutionContext.global)
    }
  }

  class OpenAction(manager: FileManager, parent: Component)
  extends ExceptionCatchingAction(loc"Open$Ellipsis", parent)
  with MenuAction {
    category    = UserAction.FileCategory
    group       = UserAction.FileOpenGroup
    rank        = 2
    accelerator = UserAction.KeyBindings.keystroke('O', withMenu = true)
    mnemonic    = KeyEvent.VK_O

    @throws(classOf[UserCancelException])
    @throws(classOf[IOException])
    override def action(): Unit = {
      manager.aboutToCloseFiles()
      manager.openFromPath(manager.userChooseLoadPath(), ModelType.Normal)
    }
  }

  class CloseWindowAction(app: App, parent: Component)
    extends ExceptionCatchingAction(loc"Close Window", parent) with MenuAction {

    category = UserAction.FileCategory
    group = UserAction.FileQuitGroup
    accelerator = UserAction.KeyBindings.keystroke('W', withMenu = true)
    mnemonic = 'C'

    override def action(): Unit = {
      App.removeInstance(app)
    }
  }

  class QuitAction(parent: Component)
  extends ExceptionCatchingAction(loc"Quit", parent)
  with MenuAction {
    category    = UserAction.FileCategory
    group       = UserAction.FileQuitGroup
    accelerator = UserAction.KeyBindings.keystroke('Q', withMenu = true)
    mnemonic    = KeyEvent.VK_Q

    override def action(): Unit = {
      try {
        App.removeAllInstances()
      } catch {
        case ex: UserCancelException => Exceptions.ignore(ex)
      }
    }
  }

  class ModelsLibraryAction(manager: FileManager, parent: Component, libraryManager: LibraryManager)
  extends ExceptionCatchingAction(loc"Models Library", parent)
  with MenuAction {
    category    = UserAction.FileCategory
    group       = UserAction.FileOpenGroup
    rank        = 3
    accelerator = UserAction.KeyBindings.keystroke('M', withMenu = true)
    mnemonic    = KeyEvent.VK_M

    @throws(classOf[UserCancelException])
    override def action(): Unit = {
      ModelsLibraryDialog.open(frame, libraryManager, { sourceURI =>
        manager.aboutToCloseFiles()
        manager.openFromURI(sourceURI, ModelType.Library)
      })
    }
  }

  class ImportClientAction(manager: FileManager, workspace: AbstractWorkspaceScala, parent: Component)
  extends ExceptionCatchingAction(loc"Import HubNet Client Interface$Ellipsis", parent)
  with MenuAction {
    category    = UserAction.FileCategory
    subcategory = UserAction.FileImportSubcategory
    mnemonic    = KeyEvent.VK_H

    var exception = Option.empty[IOException]

    def importTask(importPath: String, sectionChoice: Int): Runnable =
      new Runnable {
        def run(): Unit = {
          try {
            val uri = Paths.get(importPath).toUri
            manager.loadModel(manager.openModelURI(uri)).map(model =>
              workspace.getHubNetManager.foreach(_.importClientInterface(model, sectionChoice == 1)))
          } catch {
            case ex: IOException => exception = Some(ex)
          }
        }
      }

    @throws(classOf[UserCancelException])
    @throws(classOf[IOException])
    override def action(): Unit = {
      val importPath = org.nlogo.swing.FileDialog.showFiles(parent, loc"Import HubNet Client Interface",
                                                            java.awt.FileDialog.LOAD, null);
      val choice =
          new OptionPane(frame, loc"Import HubNet Client", loc"Which section would you like to import from?",
                         Seq(loc"Interface Tab", loc"HubNet Client"), OptionPane.Icons.question).getSelectedIndex

      if (choice != 2) {
        ModalProgressTask.onUIThread(frame, loc"Importing...", importTask(importPath, choice))
        exception.foreach(throw _)
      }
    }
  }

  class VerifyPackageAction(parent: Component, workspace: AbstractWorkspaceScala)
    extends ExceptionCatchingAction(loc"Verify Package", parent) with MenuAction {

    category = UserAction.FileCategory
    group = UserAction.FileShareGroup
    mnemonic = 'V'

    override def action(): Unit = {
      val frame: Frame = Hierarchy.getFrame(parent)

      val root: Path = Paths.get(FileDialog.showDirectories(frame, loc"Select Package Root"))

      val knownPackages: Map[String, Seq[String]] = {
        workspace.getLibraryManager.getPackageInfos.groupBy(_.codeName).map { (name, infos) =>
          (name, infos.map(_.version))
        }
      }

      PackageVerifier.verify(root, workspace.getCompilationEnvironment, knownPackages) match {
        case Success(VerifyResult(lock, size)) =>
          val dest: Path = Paths.get(FileDialog.showDirectories(frame, loc"Select Destination Directory"))
                      .resolve(s"${root.getFileName.toString}.zip")

          val output = new ZipOutputStream(new FileOutputStream(dest.toFile))

          val tracker = new ProgressTracker(tracker => {
            var processed = 0L

            Files.walk(root).forEach { path =>
              if (!Files.isDirectory(path)) {
                if (tracker.canceled)
                  throw ProgressTracker.CanceledException

                val bytes: Array[Byte] = Files.readAllBytes(path)

                output.putNextEntry(new ZipEntry(root.relativize(path).toString))
                output.write(bytes, 0, bytes.size)
                output.closeEntry()

                processed += bytes.size

                tracker.setProgress((processed.toFloat / size).min(0.99f))
              }
            }

            val bytes: Array[Byte] = lock.getBytes

            output.putNextEntry(new ZipEntry("lockfile.json"))
            output.write(bytes, 0, bytes.size)
            output.closeEntry()

            output.finish()
            output.close()

            tracker.setProgress(1)
          }, () => {
            output.close()

            Files.deleteIfExists(dest)
          })

          new ProgressDialog(frame, loc"Creating Bundle", loc"Creating package bundle...", tracker, true)

          if (!tracker.canceled) {
            new OptionPane(frame, loc"Bundling Complete", loc"Package verification and bundling complete!",
                           OptionPane.Options.Ok, OptionPane.Icons.info)
          }

        case Failure(ex) =>
          new OptionPane(frame, loc"Error", loc"Verification failed: ${ex.getMessage}", OptionPane.Options.Ok,
                         OptionPane.Icons.error)
      }
    }
  }

  class BundleIncludesAction(parent: Component, workspace: AbstractWorkspaceScala, modelLoader: AbstractModelLoader,
                             modelSaver: ModelSaver)
    extends ExceptionCatchingAction(loc"Bundle Includes/Imports", parent) with MenuAction {

    category = UserAction.FileCategory
    group = UserAction.FileShareGroup
    mnemonic = 'L'

    @throws(classOf[UserCancelException])
    @throws(classOf[IOException])
    override def action(): Unit = {
      if (workspace.getModelPath == null) {
        new OptionPane(parent, loc"Invalid Model", loc"You must save the model before bundling includes and imports.",
                       OptionPane.Options.Ok, OptionPane.Icons.error)

        return
      }

      val model: Model = modelSaver.currentModel

      workspace.compiler.findIncludes(workspace.getModelPath, model.code, workspace.getCompilationEnvironment) match {
        case Some(includes) if includes.nonEmpty =>
          val name: String = workspace.getModelFileName.stripSuffix(s".${ModelReader.modelSuffix}")
          val path: String = FileDialog.showFiles(parent, loc"Save As", AWTFileDialog.SAVE,
                                                  s"$name-bundled.${ModelReader.modelSuffix}")

          try {
            val bundled: Seq[BundledInclude] = includes.collect {
              case (original, IncludeSource(file, isImport)) if file.endsWith(".nls") || file.endsWith(".nlm") =>
                val path: Path = Paths.get(file)

                if (!isImport && Paths.get(original).isAbsolute)
                  throw BundleException(loc"""|This model includes a file using an absolute path, which cannot be
                                              |bundled. To bundle it with the model, ensure that it is located in the
                                              |current model's folder, one of its child folders, or the package
                                              |repository, and that it is included with a relative path.""")

                def modelRelative: Option[String] = {
                  Option(Paths.get(workspace.getModelDir).relativize(path).normalize.toString)
                    .filter(!_.startsWith("..")).map(PathUtils.standardize)
                }

                def repoRelative: Option[String] = {
                  Option(PackageManager.userPackagesPath.relativize(path).normalize.toString)
                    .filter(!_.startsWith("..")).map(PathUtils.standardize).map(_.split("/", 2) match {

                    case Array(dir, rest) =>
                      s"${"-\\d+\\.\\d+\\.\\d+$".r.replaceFirstIn(dir, "")}/$rest"
                  })
                }

                val relative: Option[String] = modelRelative.orElse(repoRelative)

                relative match {
                  case Some(rel) =>
                    if (isImport) {
                      BundledInclude(rel.toLowerCase, Files.readString(path), true)
                    } else {
                      BundledInclude(rel, Files.readString(path), false)
                    }

                  case _ =>
                    throw BundleException(loc"""|This model includes a file located above the current model's folder,
                                                |which cannot be bundled. To bundle it with the model, ensure that it is
                                                |located in the current model's folder, one of its child folders, or the
                                                |package repository, and that it is included with a relative path.""")
                }
            }.toSeq

            modelLoader.save(model.copy(modules = Map(), includes = bundled),
                             Paths.get(FileIO.ensureExtension(path, ModelReader.modelSuffix)).toUri)
          } catch {
            case BundleException(message) =>
              new OptionPane(parent, loc"Invalid Model", message, OptionPane.Options.Ok, OptionPane.Icons.error)
          }

        case _ =>
          new OptionPane(parent, loc"Invalid Model",
                         loc"This model does not contain any included files or imported modules.",
                         OptionPane.Options.Ok, OptionPane.Icons.error)
      }
    }

    private case class BundleException(message: String) extends Exception(message)
  }

  class UploadToModelingCommonsAction(parent: Component)
    extends ExceptionCatchingAction(loc"Upload To Modeling Commons", parent) with MenuAction {

    category = UserAction.FileCategory
    group = UserAction.FileShareGroup
    mnemonic = 'U'

    override def action(): Unit = {
      Analytics.modelingCommonsOpen()

      BrowserLauncher.openURI(parent, new URI("https://www.modelingcommons.org/models/upload"))
    }
  }

  class SaveAsNetLogoWebAction(manager: FileManager, workspace: AbstractWorkspaceScala, modelSaver: ModelSaver, parent: Component)
  extends ExceptionCatchingAction(loc"Save As NetLogo Web...", parent)
  with MenuAction {
    category = UserAction.FileCategory
    group    = UserAction.FileShareGroup
    mnemonic = 'W'

    // disabled for 3-D since you can't do that in NetLogo Web - RG 9/10/15
    setEnabled(!Version.is3D)

    @throws(classOf[UserCancelException])
    @throws(classOf[IOException])
    override def action(): Unit = {
      val exportPath = FileDialog.showFiles(parent, loc"Saving as NetLogo Web HTML Page", AWTFileDialog.SAVE,
                                            suggestedFileName)

      val exportFile = new File(exportPath)
      val saver = NetLogoWebSaver(exportPath)

      val modelString = modelToSave
      val includes = collectIncludes(modelString)

      val text = loc"""|This model contains included files, which are not supported in NetLogo Web.
                       |The contents of these files will be merged with the main code."""

      if (includes.nonEmpty &&
        new OptionPane(parent, loc"Warning", text, OptionPane.Options.OkCancel, OptionPane.Icons.warning)
          .getSelectedIndex != 0)
        throw new UserCancelException()

      Analytics.saveAsNetLogoWeb()

      saver.save(modelString, exportFile.getName, includes)
    }

    @throws(classOf[UserCancelException])
    def suggestedFileName: String = {
      if (workspace.getModelType == ModelType.New) {
        manager.saveModel(false)
        val index = workspace.getModelFileName.lastIndexOf(".nlogo")
        if (index == -1)
          workspace.getModelFileName
        else
          workspace.getModelFileName.substring(0, index) + ".html"
      } else
        workspace.modelNameForDisplay + ".html"
    }

    @throws(classOf[UserCancelException])
    @throws(classOf[IOException])
    def modelToSave: String = {
      if (doesNotMatchWorkingCopy && userWantsLastSaveExported())
        modelSaver.modelAsString(modelSaver.priorModel, "nlogox")
      else
        modelSaver.modelAsString(modelSaver.currentModel, "nlogox")
    }

    @throws(classOf[UserCancelException])
    private def userWantsLastSaveExported(): Boolean = {
      val (message, option) = {
        if (workspace.getModelType == ModelType.Normal) {
          (loc"Export model from last save or from open copy?", loc"From last save")
        } else {
          (loc"Export model from Models Library or open copy?", loc"From Models Library")
        }
      }

      val choice = new OptionPane(parent, loc"Choose Export Source", message, Seq(option, loc"From open copy"),
                                  OptionPane.Icons.question).getSelectedIndex
      if (choice == 0)
        true
      else if (choice == 1)
        false
      else
        throw new UserCancelException()
    }

    // We compare last saved to current save here because dirtyMonitor doesn't
    // report if UI values (sliders, etc.) have been changed - RG 9/10/15
    private def doesNotMatchWorkingCopy: Boolean = {
      modelSaver.priorModel != modelSaver.currentModel
    }

    @throws(classOf[IOException])
    private def collectIncludes(str: String): Seq[(String, String)] = {
      val includes = workspace.compiler.findIncludes(workspace.getModelPath, str, workspace.getCompilationEnvironment)

      if (includes.isEmpty)
        return Nil

      includes.get.flatMap({ case (name, include) =>
        val file = scala.io.Source.fromFile(include.file)
        val source = file.mkString

        file.close()

        (name, source) +: collectIncludes(source)
      }).toList
    }
  }

  class ConvertNlsAction(
    tab:                TemporaryCodeTab,
    modelSaver:         ModelSaver,
    convertIncludeFile: ConvertIncludeFile,
    workspace:          AbstractWorkspaceScala,
    controller:         FileController)
  extends ExceptionCatchingAction(loc"Convert from 5.3.1 to 6.0", tab)
  with MenuAction{
    category = UserAction.EditCategory
    group    = "ConversionGroup"

    override def action(): Unit = {
      for {
        name <- tab.filename.toOption
        path <- FileIO.resolvePath(name, Paths.get(workspace.getModelPath))
      } {
        convertIncludeFile.apply(path, modelSaver.currentModel, tab.innerSource) match {
          case SuccessfulConversion(originalModel, m) => tab.innerSource = m.code
          case failure: FailedConversionResult =>
            controller.showAutoconversionError(failure, loc".nls file").foreach { m =>
              tab.innerSource = m.code
            }
        }
      }
    }
  }

  class ManageResourcesAction(manager: FileManager, workspace: AbstractWorkspaceScala, parent: Component)
    extends ExceptionCatchingAction(loc"Manage Bundled Resources", parent) with MenuAction {

    category = UserAction.FileCategory
    group = UserAction.FileResourcesGroup
    rank = 1
    mnemonic = 'B'

    override def action(): Unit = {
      new ResourceManagerDialog(workspace.asInstanceOf[GUIWorkspace].getFrame, workspace).setVisible(true)
    }
  }

}

import FileManager._

/** This class manages a number of file operations. Much of the code in here used to live in
 *  fileMenu, but it's obviously undesirable to couple the behavior in this class too closely to
 *  its presentation (the menu) */
class FileManager(app: App,
  workspace: AbstractWorkspaceScala,
  modelLoader: AbstractModelLoader,
  modelConverter: ModelConversion,
  dirtyMonitor: DirtyMonitor,
  modelSaver: ModelSaver,
  eventRaiser: AnyRef,
  parent: Container,
  tabManager: TabManager,
  workspaceFactory: WorkspaceFactory,
  labManager: LabManagerInterface,
  testing: Boolean)
    extends OpenModelEvent.Handler
    with LoadModelEvent.Handler {
  private var firstLoad: Boolean = true

  val controller = new FileController(parent, workspace)

  def handle(e: OpenModelEvent): Unit = {
    openFromPath(e.path, ModelType.Library, e.shouldAutoInstallLibs)
  }

  def handle(e: LoadModelEvent): Unit = {
    modelSaver.setCurrentModel(e.model)
  }

  private[app] def aboutToCloseFiles(): Unit = {
    if (labManager.anyRunning &&
        new OptionPane(parent, loc"Warning",
                       loc"A BehaviorSpace experiment is currently running. Do you want to abort it?",
                       OptionPane.Options.YesNo, OptionPane.Icons.warning).getSelectedIndex != 0)
      throw new UserCancelException

    labManager.abort()

    val message = loc"""|You have a paused BehaviorSpace experiment. Do you want to leave this model and discard the
                        |experiment data?"""

    if (labManager.anyPaused &&
        new OptionPane(parent, loc"Warning", message, OptionPane.Options.YesNo, OptionPane.Icons.warning)
          .getSelectedIndex != 0)
      throw new UserCancelException

    if (dirtyMonitor.modelDirty) {
      if (!testing && Dialogs.userWantsToSaveFirst(loc"this model", parent)) {
        saveModel(false)
      } else {
        dirtyMonitor.discardNewAutoSaves()
      }
    }

    new AboutToCloseFilesEvent().raise(eventRaiser)
  }

  @throws(classOf[UserCancelException])
  def quit(): Unit = {
    aboutToCloseFiles()
    ModelConfig.pruneConfigs()
    new AboutToQuitEvent().raise(eventRaiser)
    workspace.getExtensionManager.reset()
  }

  /**
   * opens a model from a file path.
   */
  def openFromPath(path: String, modelType: ModelType, shouldAutoInstallLibs: Boolean = false): Unit = {
    openFromURI(new File(path).toURI, modelType, shouldAutoInstallLibs)
  }

  def openFromURI(uri: URI, modelType: ModelType, shouldAutoInstallLibs: Boolean = false): Unit = {
    val newUri = ModelConfig.findModelAutoSave(Paths.get(uri).toString) match {
      case Some(path) if !testing =>
        if (new OptionPane(parent, loc"Recover Autosave",
                           loc"NetLogo found an autosave for this model. Would you like to recover it?",
                           OptionPane.Options.YesNo, OptionPane.Icons.info).getSelectedIndex == 0) {
          path.toUri
        } else {
          uri
        }

      case _ => uri
    }

    loadModel(openModelURI(newUri)).foreach { m =>
      openFromModel(m, uri, modelType, shouldAutoInstallLibs)

      if (modelType == ModelType.Normal && newUri != uri) {
        saveModel(false)
      } else {
        dirtyMonitor.discardNewAutoSaves()
      }
    }
  }

  private def openModelURI(uri: URI): (OpenModel.Controller) => Option[Model] =
    ((fileController: OpenModel.Controller) => OpenModelFromURI(uri, fileController, modelLoader, modelConverter, Version))

  def openFromSource(uri: URI, modelSource: String, modelType: ModelType): Unit = {
    loadModel((fileController: OpenModel.Controller) =>
      OpenModelFromSource(uri, modelSource, fileController, modelLoader, modelConverter, Version))
        .foreach(m => openFromModel(m, uri, modelType))
  }

  /**
   * Opens a model from the Model object.
   * This must be called from the Swing event dispatch thread.
   */
  def openModel(uri: URI, model: Model, modelType: ModelType): Unit = {
    openFromModel(model, uri, modelType)
  }

  def openTempFile(path: String): Unit = {
    tabManager.openExternalFile(path)
  }

  private def runLoad( linkParent: Container, uri: URI, model: Model, modelType: ModelType
                     , shouldAutoInstallLibs: Boolean): Unit = {
    val convertWidgetSizes = {
      if (Version.numericValue(model.version) > Version.numericValue("NetLogo 6.4.0")) {
        false
      } else {
        val message = loc"""|The widgets in this model can be converted to the new larger sizes for NetLogo 7. They
                            |can also be repositioned to retain the original spacing between widgets. Either way, you
                            |will likely need to make further adjustments afterward."""

        new OptionPane(parent, loc"Convert Widgets to New Sizes", message,
                       Seq(loc"Resize and adjust positions", loc"Skip"), OptionPane.Icons.info)
          .getSelectedIndex == 0
      }
    }

    ReconfigureWorkspaceUI(linkParent, uri, modelType, model, workspace, shouldAutoInstallLibs, convertWidgetSizes)

    if (modelType == ModelType.Normal)
      FileDialog.setDirectory(workspace.fileManager.prefix)
  }

  private def loadModel(openModel: (OpenModel.Controller) => Option[Model]): Option[Model] = {
    val result = ModalProgressTask.runForResultOnBackgroundThread(
      Hierarchy.getFrame(parent), loc"Loading...", () => {}, Unit => openModel(controller))
    if (result.isEmpty) {
      new LoadErrorEvent().raise(eventRaiser)
    }
    result
  }

  @throws(classOf[UserCancelException])
  @throws(classOf[IOException])
  def newModel(): Unit = {
    try {
      openFromModel(modelLoader.emptyModel(modelSuffix), getClass.getResource(emptyModelPath).toURI, ModelType.New)
    } catch  {
      case ex: URISyntaxException =>
        println("Unable to locate empty model: " + emptyModelPath)
    }
  }

  @throws(classOf[UserCancelException])
  private[app] def saveModel(saveAs: Boolean): Unit = {
    val isNew = workspace.getModelPath == null

    val saveThunk = {
      val newFormat =
        workspace.getModelFileName != null && (workspace.getModelFileName.endsWith(".nlogox") ||
                                               workspace.getModelFileName.endsWith(".nlogox3d"))
      val saveModel = if (saveAs || !newFormat) SaveModelAs else SaveModel
      saveModel(currentModel, modelLoader, controller, workspace, Version)
    }

    // if there's no thunk, the user canceled the save
    saveThunk.foreach { thunk =>
      val saver = new Saver(thunk, isNew)

      ModalProgressTask.onUIThread(Hierarchy.getFrame(parent), loc"Saving...", saver)

      if (! saver.result.isDefined)
        throw new UserCancelException()

      saver.result match {
        case Some(Failure(e: Throwable)) =>
          new OptionPane(parent, loc"NetLogo", loc"Error while saving file: ${e.getMessage}", OptionPane.Options.Ok,
                         OptionPane.Icons.error)
        case _ =>
          ModelConfig.setLastModified(workspace.getModelPath)
      }
    }
  }

  private def openFromModel( model: Model, uri: URI, modelType: ModelType
                           , shouldAutoInstallLibs: Boolean = false): Unit = {
    if (firstLoad) {
      firstLoad = false
      runLoad(parent, uri, model, modelType, shouldAutoInstallLibs)
    } else {
      val loader = new Runnable {
        override def run(): Unit = {
          runLoad(parent, uri, model, modelType, shouldAutoInstallLibs)
        }
      }

      ModalProgressTask.onUIThread(Hierarchy.getFrame(parent), loc"Loading...", loader)
    }
  }

  @throws(classOf[UserCancelException])
  private def userChooseLoadPath(): String = {
    FileDialog.showFiles(parent, loc"Open", AWTFileDialog.LOAD, null)
  }

  private class Saver(val thunk: () => Try[URI], isNew: Boolean) extends Runnable {
    var result = Option.empty[Try[URI]]

    def run(): Unit = {
      new AboutToSaveModelEvent().raise(eventRaiser)
      val r = thunk()
      r.foreach { uri =>
        val path = Paths.get(uri).toString
        modelSaver.setCurrentModel(modelSaver.currentModel.copy(version = Version.version))
        new ModelSavedEvent(path, isNew).raise(eventRaiser)
      }
      result = Some(r)
    }
  }

  def currentModel: Model = modelSaver.currentModel

  def actions: Seq[MenuAction] = {
    Seq(
      new NewAction(this, parent),
      new NewWindowAction(parent),
      new OpenAction(this, parent),
      new ModelsLibraryAction(this, parent, workspace.getLibraryManager),
      new VerifyPackageAction(parent, workspace),
      new BundleIncludesAction(parent, workspace, modelLoader, modelSaver),
      new UploadToModelingCommonsAction(parent),
      new SaveAsNetLogoWebAction(this, workspace, modelSaver, parent),
      new ImportClientAction(this, workspace, parent),
      new ManageResourcesAction(this, workspace, parent),
      new CloseWindowAction(app, parent)
    ) ++ {
      if (System.getProperty("os.name").toLowerCase.startsWith("mac")) {
        Seq()
      } else {
        Seq(new QuitAction(parent))
      }
    }
  }

  def saveModelActions(parent: Component) = {
    def saveAction(saveAs: Boolean) =
      new ExceptionCatchingAction(
        if (saveAs) loc"Save As$Ellipsis" else loc"Save",
        parent)
      with MenuAction {
        category = UserAction.FileCategory
        group = UserAction.FileSaveGroup
        accelerator = UserAction.KeyBindings.keystroke('S', withMenu = true, withShift = saveAs)
        rank = 0

        if (saveAs) {
          mnemonic = 'A'
          mnemonicIndex = 5
        } else {
          mnemonic = 'S'
        }

        @throws(classOf[UserCancelException])
        override def action(): Unit = {
          tabManager.getSelectedTab match {
            case tempTab: TemporaryCodeTab => tempTab.save(saveAs)
            case _ => saveModel(saveAs)
          }

          tabManager.saveOpenTabs()
        }
      }

    Seq(saveAction(false), saveAction(true))
  }

  def convertTabAction(t: TemporaryCodeTab): MenuAction = {
    val version =
      if (Version.is3D) "NetLogo 3D 5.3.1"
      else              "NetLogo 5.3.1"
    val convertIncludeFile = new ConvertIncludeFile(modelConverter, version)
    new ConvertNlsAction(t, modelSaver, convertIncludeFile, workspace, controller)
  }

  // used by file watcher thread to prevent unnecessary model reloads (Isaac B 1/20/26)
  def modelMatchesFile(): Boolean = {
    Files.readString(Paths.get(workspace.getModelPath)) ==
      modelSaver.modelAsString(modelSaver.currentModel, ModelReader.modelSuffix)
  }
}
