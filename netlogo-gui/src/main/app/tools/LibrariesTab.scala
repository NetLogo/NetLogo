// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.app.tools

import java.awt.{ Component, EventQueue, Font, Toolkit }
import java.awt.event.KeyEvent
import java.io.IOException
import java.nio.file.Path
import java.util.Locale
import javax.swing.{ Icon, JLabel, JList, ListCellRenderer }
import javax.swing.border.LineBorder
import javax.swing.event.{ AncestorEvent, AncestorListener }

import org.nlogo.api.{ AppInterface, LibraryManager, PackageDepException, Version }
import org.nlogo.core.{ ExtensionInfo, LibraryInfo, LibraryStatus, LocaleContext, Model, PackageInfo, Token, TokenType }
import org.nlogo.swing.{ AutomationUtils, BoxAlign, BoxColumn, BoxRow, BrowserLauncher, Button, CheckBox, EmptyIcon,
                         FocusUtils, MaximumHeight, OptionPane, ProgressDialog, ProgressTracker, ScrollPane, TextArea,
                         TextField, Utils, VerticalStrut, Zoomable, ZoomableBorder }
import org.nlogo.theme.{ InterfaceColors, ThemeSync }
import org.nlogo.workspace.ModelsLibrary

import scala.collection.mutable.Buffer

object LibrariesTab {
  // this may look overly complex, but when rewriting the user's source code, we need to be absolutely sure
  // that we're doing the right thing, otherwise we might break things. the following code tokenizes the source,
  // preserving all whitespace and comments. it then tries to find an existing valid extensions directive. if it
  // can't find an extensions directive regardless of its validity, it adds a new extensions directive to the top
  // of the source. if it finds an extensions directive that is in valid, it rejects the operation. if it finds a
  // valid extensions directive, it adds any new extensions from the specified list to that directive.
  // (Isaac B 7/25/25)
  def addExtsToSource(source: String, requiredExts: Set[String],
                      tokenizeSource: String => Iterator[Token]): Option[String] = {
    if (requiredExts.isEmpty)
      return Option(source)

    val (prefix, rest) = tokenizeSource(source).span(token => token.tpe != TokenType.Keyword ||
                                                              token.text.toUpperCase(Locale.US) != "EXTENSIONS")

    if (rest.nextOption.isDefined) {
      val (beforeList, list) = rest.span(token => token.tpe == TokenType.Comment ||
                                                  token.tpe == TokenType.Whitespace)

      if (list.nextOption.exists(_.tpe == TokenType.OpenBracket)) {
        val (contents, suffix) = list.span(token => token.tpe == TokenType.Ident ||
                                                    token.tpe == TokenType.Comment ||
                                                    token.tpe == TokenType.Whitespace)

        if (suffix.nextOption.exists(_.tpe == TokenType.CloseBracket)) {
          val existing = contents.toSeq
          val extNames = requiredExts -- existing.filter(_.tpe == TokenType.Ident)
                                                 .map(_.text.toLowerCase(Locale.US)).toSet

          val newExts = {
            if (extNames.isEmpty) {
              existing.map(_.text).mkString
            } else {
              extNames.toSeq.sorted.mkString(" ", " ", " ") + existing.map(_.text).mkString.stripLeading
            }
          }

          Some(prefix.map(_.text).mkString + "extensions" + beforeList.map(_.text).mkString + "[" + newExts + "]" +
               suffix.map(_.text).mkString)
        } else {
          None
        }
      } else {
        None
      }
    } else {
      Some(s"extensions [ ${requiredExts.toSeq.sorted.mkString(" ")} ]\n$source")
    }
  }

  def addPkgsToSource(source: String, packages: Set[String]): String = {
    if (packages.nonEmpty) {
      packages.map(name => s"import $name").mkString("", "\n", s"\n$source")
    } else {
      source
    }
  }
}

// this tab can be converted back to a `JTabbedPane` once other libraries are added, like code modules or models.
// -JeremyB April 2019
class LibrariesTab( category:        String
                  , dialog:          LibrariesDialog
                  , app:             AppInterface
                  , manager:         LibraryManager
                  , recompile:       () => Unit
                  , tokenizeSource:  String => Iterator[Token]
                  , updateSource:    ((String) => String) => Unit
                  , extPathMappings: Map[String, Path]
                  ) extends BoxColumn(6) with ThemeSync {

  import LibrariesTab._

  private def install(info: LibraryInfo): Unit = {
    info match {
      case ext: ExtensionInfo =>
        manager.installExtension(ext)

      case pkg: PackageInfo =>
        manager.installPackage(pkg)
    }
  }

  private def uninstall(info: LibraryInfo): Unit = {
    info match {
      case ext: ExtensionInfo =>
        manager.uninstallExtension(ext)

      case pkg: PackageInfo =>
        manager.uninstallPackage(pkg)
    }
  }

  private val listModel = new LibraryListModel(filterLibs)

  EventQueue.invokeLater(() => listModel.setExtensions(manager.getExtensionInfos))

  manager.onLibInfoChange { exts =>
    EventQueue.invokeLater(() => {
      listModel.setExtensions(exts)
      updateSidebar()
    })
  }

  private val libraryList = new JList[LibraryInfo](listModel) with FocusUtils with Zoomable with ThemeSync {
    setCellRenderer(new CellRenderer)

    override def syncTheme(): Unit = {
      setBackground(InterfaceColors.dialogBackground())
      setFocusColor(InterfaceColors.focus())
    }
  }

  private val magIcon = new JLabel with Zoomable {
    setIcon(Utils.iconScaledWithColor(this, "/images/find.png", 15, 15, () => InterfaceColors.toolbarImage()))
  }

  private val filterField = new TextField with MaximumHeight

  private val extsCheck = new CheckBox(loc"Extensions", _ => listModel.filter(filterField.getText)) {
    setSelected(true)
  }

  private val pkgsCheck = new CheckBox(loc"Packages", _ => listModel.filter(filterField.getText)) {
    setSelected(true)
  }

  private val libraryScroll = new ScrollPane(libraryList)

  private val addToModelButton = new Button(loc"Add to Model", () => {
    val libs: Seq[LibraryInfo] = selectedValues.toSeq

    val toInstall: Seq[LibraryInfo] = libs.filter {
      case ext: ExtensionInfo =>
        ext.isVersionRequirementMet(Version.version) && ext.status != LibraryStatus.UpToDate

      case pkg: PackageInfo =>
        !manager.packageExists(pkg)
    }

    val selected: Array[Int] = libraryList.getSelectedIndices

    if (toInstall.isEmpty || perform(loc"Installing", toInstall, wrappedInstall)) {
      updateSource { source =>
        val (extensions, packages) = libs.partition(_.isExtension) match {
          case (exts, pkgs) => (exts.map(_.name).toSet, pkgs.map(_.name).toSet)
        }

        addExtsToSource(source, extensions, tokenizeSource) match {
          case Some(newSource) =>
            addPkgsToSource(newSource, packages)

          case _ =>
            val message = loc"""|Failed to add selected extensions to the Code tab. Please ensure that\n
                                |your code is formatted correctly before using this tool."""

            new OptionPane(this, loc"Error", message, OptionPane.Options.Ok, OptionPane.Icons.error)

            source
        }
      }

      recompile()
    }

    updateSidebar()

    EventQueue.invokeLater(() => {
      libraryList.setSelectedIndices(selected)
      libraryList.requestFocus()
    })
  })

  private val homepageButton = new Button(loc"Homepage", () => {
    (selectedValue match {
      case ext: ExtensionInfo =>
        Option(ext.homepage.toURI)

      case pkg: PackageInfo =>
        manager.getDetails(pkg).get.homepage.map(_.toURI)
    }).foreach(BrowserLauncher.openURI(LibrariesTab.this, _))
  })

  private val info = new TextArea(2, 28) {
    setFocusable(false)
  }

  private val infoScroll = new ScrollPane(info)

  private val modelVersionLabel = new JLabel(loc"In Model: ") with Zoomable {
    setBaseFont(getFont.deriveFont(Font.BOLD))
  }

  private val latestVersionLabel  = new JLabel(loc"Latest Version: ") with Zoomable {
    setBaseFont(getFont.deriveFont(Font.BOLD))
  }

  private val minNetLogoVersionLabel = new JLabel(loc"Minimum NetLogo Version: ") with Zoomable {
    setBaseFont(getFont.deriveFont(Font.BOLD))
  }

  private val modelVersion = new JLabel with Zoomable
  private val latestVersion = new JLabel with Zoomable
  private val minNetLogoVersion = new JLabel with Zoomable

  private val modelVersionPanel = new BoxRow(Seq(modelVersionLabel, modelVersion))

  private val nlvPanel = new BoxRow(Seq(minNetLogoVersionLabel, minNetLogoVersion))

  locally {

    import org.nlogo.swing.Implicits.thunk2documentListener

    info.setLineWrap(true)
    info.setWrapStyleWord(true)
    info.setEditable(false)

    add(new BoxRow(Seq(magIcon, filterField), 6))
    add(new BoxRow(Seq(extsCheck, pkgsCheck), 6, BoxAlign.Start))
    add(new BoxRow(Seq(
      libraryScroll,
      new BoxColumn(Seq(
        new BoxRow(Seq(
          addToModelButton,
          homepageButton
        ), 6) with MaximumHeight,
        new VerticalStrut(6),
        modelVersionPanel,
        new BoxRow(Seq(latestVersionLabel, latestVersion)),
        nlvPanel,
        new VerticalStrut(6),
        infoScroll
      ))
    ), 6))

    libraryList.addListSelectionListener(_ => updateSidebar())
    libraryList.setSelectedIndex(0)

    filterField.getDocument.addDocumentListener(() => listModel.filter(filterField.getText))

    updateSidebar()

  }

  this.addAncestorListener(new AncestorListener {
    override def ancestorAdded  (e: AncestorEvent): Unit = {}
    override def ancestorMoved  (e: AncestorEvent): Unit = {}
    override def ancestorRemoved(e: AncestorEvent): Unit = {
      libraryList.setSelectedIndex(0)
      filterField.setText("")
    }
  })

  def selectLibrary(name: String): Unit = {
    filterField.setText(name)

    EventQueue.invokeLater(() => {
      libraryList.setSelectedIndex(0)
      libraryList.requestFocus()
    })
  }

  private def updateSidebar(): Unit = {

    addToModelButton.setEnabled(selectedValues.exists(lib => !inModel(lib.name)))
    homepageButton.setEnabled(numSelected == 1)

    selectedValue match {
      case ext: ExtensionInfo =>
        if (numSelected == 1 && inModel(ext.name)) {
          modelVersionPanel.setVisible(true)
          modelVersion.setText(ext.installedVersionOpt.getOrElse("N/A"))
        } else {
          modelVersionPanel.setVisible(false)
        }

        latestVersion.setText(ext.version)
        minNetLogoVersion.setText(ext.minNetLogoVersion.getOrElse(""))

        nlvPanel.setVisible(numSelected == 1 && !ext.minNetLogoVersion.isEmpty)

        if (numSelected == 1) {
          if (ext.isVersionRequirementMet(Version.version)) {
            info.setText(ext.longDescription)
          } else {
            info.setText(loc"""|This version of ${ext.displayName} can only be used with NetLogo version
                               |${ext.minNetLogoVersion.get} or newer.\n\nYou can download the latest version of NetLogo
                               |at https://www.netlogo.org/download\n\n${ext.longDescription}""")
          }
        } else {
          info.setText("")
        }

        info.select(0, 0)

        if (numSelected == 1) {
          homepageButton.setToolTipText(ext.homepage.toString)
        } else {
          homepageButton.setToolTipText(null)
        }

      case pkg: PackageInfo =>
        if (numSelected == 1 && inModel(pkg.name)) {
          modelVersionPanel.setVisible(true)
          modelVersion.setText(moduleVersions(pkg.name).mkString(", "))
        } else {
          modelVersionPanel.setVisible(false)
        }

        latestVersion.setText(pkg.version)

        nlvPanel.setVisible(false)

        info.setText("Loading description...")
        info.select(0, 0)

        homepageButton.setToolTipText(null)
        homepageButton.setEnabled(false)

        manager.getDetails(pkg).foreach { details =>
          def run(): Unit = {
            info.setText(details.longDesc)
            info.select(0, 0)

            if (numSelected == 1) {
              details.homepage.foreach { url =>
                homepageButton.setToolTipText(url.toString)
                homepageButton.setEnabled(true)
              }
            }
          }

          if (EventQueue.isDispatchThread) {
            run()
          } else {
            EventQueue.invokeLater(() => run())
          }
        }

      case null => // It's `null` when the download fails --JAB (3/6/19)
        addToModelButton.setEnabled(false)
        homepageButton.setEnabled(false)

        info.setText("")
        info.select(0, 0)
    }

    revalidate()
    repaint()

  }

  private def numSelected:   Int         = libraryList.getSelectedIndices.length
  private def selectedValue: LibraryInfo = libraryList.getSelectedValue

  private def selectedValues: Buffer[LibraryInfo] = {
    import scala.jdk.CollectionConverters.ListHasAsScala
    libraryList.getSelectedValuesList.asScala
  }

  private def wrappedInstall(lib: LibraryInfo): Boolean = {
    try {
      install(lib)

      true
    } catch {
      case ex: IOException =>
        val downloadURL: String = lib match {
          case ext: ExtensionInfo => ext.downloadURL.toString
          case pkg: PackageInfo => manager.getDetails(pkg).get.bundleURL.toString
        }

        val message = loc"""|We couldn't download $downloadURL.\n
                            |Check your Internet connectivity. If you think the URL is incorrect or unreachable,\n
                            |please report to us at https://github.com/NetLogo/NetLogo/issues, or to
                            |bugs@ccl.northwestern.edu, with details."""

        new OptionPane(this, loc"Error", message, OptionPane.Options.Ok, OptionPane.Icons.error)

        false

      case PackageDepException(parent, parentVersion, child, childVersion) =>
        new OptionPane(this, loc"Error",
                       loc"""Failed to locate package "$child", a required dependency of package "$parent".""",
                       OptionPane.Options.Ok, OptionPane.Icons.error)

        false
    }
  }

  private def filterLibs(info: LibraryInfo, text: String): Boolean = {
    ((info.isExtension && extsCheck.isSelected) || (!info.isExtension && pkgsCheck.isSelected)) &&
      s"${info.name}${info.shortDesc}".toLowerCase.contains(text.toLowerCase)
  }

  private def inModel(name: String): Boolean = {
    val model: Model = app.getModel

    model.extensions.contains(name) || model.modules.exists(_._1.name == name)
  }

  private def moduleVersions(name: String): Set[String] =
    app.getModel.modules.filter(_._1.name == name).map(_._2).toSet

  private def perform(opName: String, libs: Seq[LibraryInfo], fn: LibraryInfo => Boolean): Boolean = {
    val category: String = {
      val exts: Int = libs.count(_.isExtension)

      if (exts == libs.size) {
        if (exts == 1) {
          loc"extension"
        } else {
          loc"extensions"
        }
      } else if (exts == 0) {
        if (libs.size == 1) {
          loc"package"
        } else {
          loc"packages"
        }
      } else {
        loc"libraries"
      }
    }

    val tracker = new ProgressTracker(tracker => {
      libs.forall(fn)

      // reload extension sample models (Isaac B 12/11/26)
      ModelsLibrary.rootNode = None

      tracker.setProgress(1)
    }, () => {})

    new ProgressDialog(dialog, opName, loc"$opName ${libs.size} $category...", tracker, false)

    !tracker.canceled
  }

  private class CellRenderer extends BoxRow(6) with ListCellRenderer[LibraryInfo] {
    private val upToDateIcon: Icon = Utils.iconScaledWithColor(this, "/images/check.png", 24, 24,
                                                               () => InterfaceColors.checkFilled())
    private val warningIcon: Icon = Utils.iconScaledWithColor(this, "/images/exclamation-triangle.png", 24, 24,
                                                              () => InterfaceColors.warningIcon())
    private val noIcon: Icon = new EmptyIcon(this, 24, 24)

    private val iconLabel = new JLabel
    private val descLabel = new JLabel with Zoomable

    private val nameLabel = new JLabel with Zoomable {
      setBaseFont(getFont.deriveFont(14.0f).deriveFont(Font.BOLD))
    }

    private val categoryLabel = new JLabel

    private val extensionIcon: Icon = Utils.iconScaled(this, "/images/extension.png", 16, 16)
    private val packageIcon: Icon = Utils.iconScaled(this, "/images/package.png", 16, 16)

    setOpaque(true)
    setBorder(new ZoomableBorder(6, 6, 6, 6))

    add(iconLabel)
    add(new BoxColumn(Seq(
      new BoxRow(Seq(
        nameLabel,
        categoryLabel
      ), 6, BoxAlign.Start),
      new BoxRow(descLabel, BoxAlign.Start)
    ), 6))

    override def getListCellRendererComponent(list: JList[? <: LibraryInfo], value: LibraryInfo, index: Int,
                                              isSelected: Boolean, hasFocus: Boolean): Component = {

      iconLabel.setIcon(statusIcon(value.status, value.name))
      nameLabel.setText(value.displayName)
      descLabel.setText(value.shortDesc)
      categoryLabel.setIcon(categoryIcon(value.isExtension))

      if (isSelected) {
        setBackground(InterfaceColors.dialogBackgroundSelected())

        nameLabel.setForeground(InterfaceColors.dialogTextSelected())
        descLabel.setForeground(InterfaceColors.dialogTextSelected())
      } else {
        setBackground(InterfaceColors.dialogBackground())

        nameLabel.setForeground(InterfaceColors.dialogText())
        descLabel.setForeground(InterfaceColors.dialogText())
      }

      this
    }

    private def statusIcon(status: LibraryStatus, extName: String): Icon = {
      if (extPathMappings.contains(extName)) {
        warningIcon
      } else if (inModel(extName)) {
        upToDateIcon
      } else {
        noIcon
      }
    }

    private def categoryIcon(extension: Boolean): Icon = {
      if (extension) {
        extensionIcon
      } else {
        packageIcon
      }
    }
  }

  override def syncTheme(): Unit = {
    filterField.syncTheme()

    extsCheck.setForeground(InterfaceColors.dialogText())
    pkgsCheck.setForeground(InterfaceColors.dialogText())

    libraryScroll.setBackground(InterfaceColors.dialogBackground())

    libraryList.syncTheme()

    addToModelButton.syncTheme()
    homepageButton.syncTheme()

    modelVersionLabel.setForeground(InterfaceColors.dialogText())
    latestVersionLabel.setForeground(InterfaceColors.dialogText())
    minNetLogoVersionLabel.setForeground(InterfaceColors.dialogText())

    modelVersion.setForeground(InterfaceColors.dialogText())
    latestVersion.setForeground(InterfaceColors.dialogText())
    minNetLogoVersion.setForeground(InterfaceColors.dialogText())

    infoScroll.setBorder(new LineBorder(InterfaceColors.textAreaBorderNoneditable()))
    infoScroll.setBackground(InterfaceColors.textAreaBackground())

    info.syncTheme()
  }

  private [app] def searchFor(text: String, expectedSize: Int): Option[Seq[LibraryInfo]] = {
    filterField.requestFocus()

    // make sure all focus-related events are processed (Isaac B 11/6/25)
    if (!AutomationUtils.waitUntil(() => filterField.hasFocus))
      return None

    val queue: EventQueue = Toolkit.getDefaultToolkit.getSystemEventQueue

    text.foreach { char =>
      queue.postEvent(new KeyEvent(filterField, KeyEvent.KEY_TYPED, System.currentTimeMillis, 0,
                                   KeyEvent.VK_UNDEFINED, char))
    }

    // wait for the list to update extension visibilities (Isaac B 11/2/25)
    if (AutomationUtils.waitUntil(() => listModel.getSize == expectedSize)) {
      Option((0 until listModel.getSize).map(listModel.getElementAt))
    } else {
      None
    }
  }

  private [app] def testInstall(info: LibraryInfo): Unit = {
    install(info)

    // wait for any resulting events to be processed (Isaac B 11/2/25)
    EventQueue.invokeAndWait(() => {})

    uninstall(info)

    // wait for any resulting events to be processed (Isaac B 11/2/25)
    EventQueue.invokeAndWait(() => {})
  }
}
