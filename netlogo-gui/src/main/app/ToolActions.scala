// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.app

import java.awt.{ Component, Frame }
import java.awt.event.{ ActionEvent, KeyEvent }
import java.io.FileOutputStream
import java.nio.file.{ Files, Path, Paths }
import java.util.zip.{ ZipEntry, ZipOutputStream }
import javax.swing.{ AbstractAction, JDialog }

import scala.util.{ Failure, Success }

import org.nlogo.api.{ AggregateManagerInterface, AppInterface, LibraryManager, PackageVerifier, VerifyResult }
import org.nlogo.app.common.{ AppTabsInterface, ExceptionCatchingAction }
import org.nlogo.app.interfacetab.WidgetPanel
import org.nlogo.app.tools.{ LibrariesDialog, PreferencesDialog }
import org.nlogo.awt.{ Hierarchy, Positioning }
import org.nlogo.core.{ LocaleContext, Token }
import org.nlogo.shape.ShapesManagerInterface
import org.nlogo.swing.{ FileDialog, OptionPane, ProgressDialog, ProgressTracker, UserAction }, UserAction._
import org.nlogo.theme.ThemeSync
import org.nlogo.window.{ AbstractWidgetPanel, CopyOnly, JFXColorPicker, LinkRoot, NLNumber }
import org.nlogo.workspace.AbstractWorkspaceScala

abstract class ShowDialogAction(name: String) extends AbstractAction(name) with ThemeSync {
  protected def createDialog(): JDialog & ThemeSync

  lazy protected val createdDialog = createDialog()

  override def actionPerformed(e: ActionEvent): Unit = {
    createdDialog.toFront()
    createdDialog.setVisible(true)
  }

  override def syncTheme(): Unit = {
    createdDialog.syncTheme()
  }
}

class ShowPreferencesDialog(frame: Frame & ThemeSync, tabs: AppTabsInterface, widgetPanel: AbstractWidgetPanel)
extends AbstractAction(locuq"Preferences [Tools]") with ThemeSync
with MenuAction {
  category = ToolsCategory
  group    = ToolsSettingsGroup
  mnemonic = 'P'

  private lazy val dialog = new PreferencesDialog(frame, tabs, widgetPanel)

  override def actionPerformed(e: ActionEvent): Unit = {
    openToTab(0)
  }

  override def syncTheme(): Unit = {
    dialog.syncTheme()
  }

  def openToTab(index: Int): Unit = {
    dialog.setSelectedIndex(index)
    dialog.toFront()
    dialog.setVisible(true)
  }
}

class OpenLibrariesDialog( frame:              Frame
                         , app:                AppInterface
                         , libManager:         LibraryManager
                         , recompile:          () => Unit
                         , tokenizeSource:     String => Iterator[Token]
                         , updateSource:       ((String) => String) => Unit
                         , getExtPathMappings: () => Map[String, Path]
                         ) extends AbstractAction(loc"Extensions and Packages") with MenuAction with ThemeSync {

  category = ToolsCategory
  group    = ToolsLibrariesGroup
  mnemonic = 'E'

  lazy val dialog = new LibrariesDialog(frame, app, libManager, recompile, tokenizeSource, updateSource,
                                        getExtPathMappings())

  def openToLibrary(query: Map[String, String]): Unit = {
    dialog.openToLibrary(query.getOrElse("name", ""))
  }

  override def actionPerformed(e: ActionEvent): Unit = {
    dialog.toFront()
    dialog.setVisible(true)
  }

  override def syncTheme(): Unit = {
    dialog.syncTheme()
  }

}

class OpenRGBAColorDialog(frame: Frame) extends ShowDialogAction(loc"Color Picker") with MenuAction {
  category = ToolsCategory
  group = ToolsDialogsGroup
  mnemonic = 'C'

  def createDialog() = new JFXColorPicker(frame, false, CopyOnly, Option(NLNumber(15)))

  override def actionPerformed(e: ActionEvent): Unit = {
    Positioning.center(createdDialog, frame)

    super.actionPerformed(e)
  }
}

class ShowShapeManager(name: String, shapeManager: => ShapesManagerInterface)
extends AbstractAction(name)
with MenuAction {
  category = ToolsCategory
  group    = ToolsDialogsGroup

  override def actionPerformed(e: ActionEvent): Unit = {
    shapeManager.init(name)
  }
}

class ShowSystemDynamicsModeler(aggregateManager: AggregateManagerInterface)
extends AbstractAction(loc"System Dynamics Modeler")
with MenuAction {
  category    = ToolsCategory
  group       = ToolsDialogsGroup
  accelerator = KeyBindings.keystroke('D', withMenu = true, withShift = true)
  mnemonic    = KeyEvent.VK_D

  override def actionPerformed(e: ActionEvent): Unit = {
    aggregateManager.showEditor()
  }
}

class OpenHubNetClientEditor(workspace: AbstractWorkspaceScala, linkRoot: LinkRoot)
extends AbstractAction(loc"HubNet Client Editor")
with MenuAction {
  category = ToolsCategory
  group    = ToolsHubNetGroup
  mnemonic = 'B'

  override def actionPerformed(e: ActionEvent): Unit = {
    workspace.getHubNetManager.foreach { mgr =>
      mgr.openClientEditor()
      linkRoot.addLinkComponent(mgr.clientEditor)
    }
  }
}

class ConvertWidgetSizes(frame: AppFrame, widgetPanel: WidgetPanel)
  extends AbstractAction(loc"Convert Widgets to New Sizes") with MenuAction {

  category = ToolsCategory
  group    = ToolsWidgetGroup
  mnemonic = 'W'

  override def actionPerformed(e: ActionEvent): Unit = {
    val prompt = loc"""|This tool converts all widgets in the current model to the new larger sizes
                       |for NetLogo 7 and adjusts their positions to retain the original spacing between widgets.
                       |You will likely need to make further adjustments after using the tool."""

    if (new OptionPane(frame, loc"Convert Widgets to New Sizes", prompt,
                       Seq(loc"Resize and adjust positions", loc"Cancel"), OptionPane.Icons.info)
          .getSelectedIndex == 0) {
      widgetPanel.convertWidgetSizes()

      frame.smartPack(frame.getPreferredSize, false)
    }
  }
}

class VerifyPackageAction(parent: Component, workspace: AbstractWorkspaceScala)
  extends ExceptionCatchingAction(loc"Verify Package", parent) with MenuAction {

  category = ToolsCategory
  group = ToolsLibrariesGroup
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
