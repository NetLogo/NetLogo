// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.app.tools

import java.awt.{ Color, Component, Dimension, EventQueue, Font, Graphics, LinearGradientPaint, Toolkit }
import java.awt.event.KeyEvent
import java.io.IOException
import java.nio.file.Path
import java.util.{ Locale, Timer, TimerTask }
import javax.swing.{ Action, DefaultListModel, Icon, JDialog, JLabel, JList, JPanel, ListCellRenderer, ListModel,
                     WindowConstants }
import javax.swing.border.LineBorder
import javax.swing.event.{ AncestorEvent, AncestorListener, ListDataEvent, ListDataListener }

import org.nlogo.api.{ AppInterface, LibraryInfoDownloader, LibraryManager, PackageDepException, Version }
import org.nlogo.core.{ LibraryInfo, LibraryStatus, LocaleContext, Model, Token, TokenType }
import org.nlogo.swing.{ AutomationUtils, BoxAlign, BoxColumn, BoxRow, BrowserLauncher, Button, EmptyIcon,
                         FilterableListModel, FocusUtils, MaximumHeight, OptionPane, Positioning, PreferredSize,
                         RichAction, ScrollPane, TextArea, TextField, Transparent, Utils, VerticalStrut, Zoomable,
                         ZoomableBorder }
import org.nlogo.theme.{ InterfaceColors, ThemeSync }
import org.nlogo.workspace.ModelsLibrary

import scala.collection.mutable.Buffer
import scala.concurrent.{ ExecutionContext, Future }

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

  private val libraries = manager.getLibraryInfos

  private def install(info: LibraryInfo): Unit = {
    if (info.isExtension) {
      manager.installExtension(info)
    } else {
      manager.installPackage(info)
    }
  }

  private def uninstall(info: LibraryInfo): Unit = {
    if (info.isExtension) {
      manager.uninstallExtension(info)
    } else {
      manager.uninstallPackage(info)
    }
  }

  private val baseListModel = new DefaultListModel[LibraryInfo]

  EventQueue.invokeLater { () => libraries.toArray.foreach(elem => baseListModel.addElement(elem)) }

  manager.onLibInfoChange {
    libs =>
      EventQueue.invokeLater {
        () =>
          baseListModel.clear()
          libs.foreach(elem => baseListModel.addElement(elem))
          updateSidebar()
      }
  }

  private val listModel   = new FilterableListModel(baseListModel, containsLib)
  private val libraryList = new JList[LibraryInfo](listModel) with FocusUtils with Zoomable with ThemeSync {
    setCellRenderer(new CellRenderer)

    override def syncTheme(): Unit = {
      setBackground(InterfaceColors.dialogBackground())
      setFocusColor(InterfaceColors.focus())
    }
  }

  private var actionIsInProgress = false

  val updateAllAction: Action =
    RichAction(loc"Update All") { _ =>

      updateAllAction.setEnabled(false)

      val libsToUpdate =
        (0 until listModel.getSize).
          map(listModel.getElementAt).
          filter(_.status == LibraryStatus.CanUpdate)

      perform(loc"Installing", libsToUpdate, wrappedInstall)

    }

  private val magIcon = new JLabel with Zoomable {
    setIcon(Utils.iconScaledWithColor(this, "/images/find.png", 15, 15, () => InterfaceColors.toolbarImage()))
  }

  private val filterField = new TextField with MaximumHeight

  private val libraryScroll = new ScrollPane(libraryList)

  private val addToModelButton = new Button(loc"Add to Model", () => {
    val libs: Seq[LibraryInfo] = selectedValues.toSeq

    val toInstall: Seq[LibraryInfo] = libs.filter { lib =>
      lib.isVersionRequirementMet(Version.version) && lib.status != LibraryStatus.UpToDate
    }

    if (toInstall.isEmpty || perform(loc"Installing", toInstall, wrappedInstall)) {
      updateSource { source =>
        val (extensions, packages) = libs.partition(_.isExtension) match {
          case (exts, pkgs) => (exts.map(_.codeName).toSet, pkgs.map(_.codeName).toSet)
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
  })

  private val homepageButton = new Button(loc"Homepage", () => {
    BrowserLauncher.openURI(LibrariesTab.this, selectedValue.homepage.toURI)
  })

  private val info = new TextArea(2, 28) {
    setFocusable(false)
  }

  private val infoScroll = new ScrollPane(info)

  private val installedVersionLabel  = new JLabel(loc"Installed Version: ") with Zoomable {
    setBaseFont(getFont.deriveFont(Font.BOLD))
  }

  private val latestVersionLabel  = new JLabel(loc"Latest Version: ") with Zoomable {
    setBaseFont(getFont.deriveFont(Font.BOLD))
  }

  private val minNetLogoVersionLabel = new JLabel(loc"Minimum NetLogo Version: ") with Zoomable {
    setBaseFont(getFont.deriveFont(Font.BOLD))
  }

  private val installedVersion = new JLabel with Zoomable
  private val latestVersion = new JLabel with Zoomable
  private val minNetLogoVersion = new JLabel with Zoomable

  private val nlvPanel = new BoxRow(Seq(minNetLogoVersionLabel, minNetLogoVersion))

  locally {

    import org.nlogo.swing.Implicits.thunk2documentListener

    info.setLineWrap(true)
    info.setWrapStyleWord(true)
    info.setEditable(false)

    add(new BoxRow(Seq(magIcon, filterField), 6))
    add(new BoxRow(Seq(
      libraryScroll,
      new BoxColumn(Seq(
        new BoxRow(Seq(
          addToModelButton,
          homepageButton
        ), 6) with MaximumHeight,
        new VerticalStrut(6),
        new BoxRow(Seq(installedVersionLabel, installedVersion)),
        new BoxRow(Seq(latestVersionLabel, latestVersion)),
        nlvPanel,
        new VerticalStrut(6),
        infoScroll
      ))
    ), 6))

    listModel.addListDataListener(
      new ListDataListener {

        override def intervalAdded(e: ListDataEvent): Unit =
          if (canUpdateInRange(listModel, e.getIndex0, e.getIndex1))
            updateAllAction.setEnabled(LibraryInfoDownloader.enabled && true)

        override def intervalRemoved(e: ListDataEvent): Unit =
          updateAllAction.setEnabled(LibraryInfoDownloader.enabled && canUpdate(listModel))

        override def contentsChanged(e: ListDataEvent): Unit =
          updateAllAction.setEnabled(LibraryInfoDownloader.enabled && canUpdate(listModel))

      }
    )

    libraryList.addListSelectionListener(_ => updateSidebar())
    libraryList.setSelectedIndex(0)

    filterField.getDocument.addDocumentListener(() => listModel.filter(filterField.getText))

    updateAllAction.setEnabled(LibraryInfoDownloader.enabled && canUpdate(listModel))

    updateSidebar()

    def canUpdate(model: ListModel[LibraryInfo]) = canUpdateInRange(model, 0, model.getSize - 1)
    def canUpdateInRange(model: ListModel[LibraryInfo], index0: Int, index1: Int) =
      (index0 to index1)
        .map(model.getElementAt)
        .exists(_.status == LibraryStatus.CanUpdate)

  }

  this.addAncestorListener(new AncestorListener {
    override def ancestorAdded  (e: AncestorEvent): Unit = {}
    override def ancestorMoved  (e: AncestorEvent): Unit = {}
    override def ancestorRemoved(e: AncestorEvent): Unit = {
      libraryList.setSelectedIndex(0)
      filterField.setText("")
    }
  })

  private def updateSidebar(): Unit = {

    if (selectedValue != null) { // It's `null` when the download fails --JAB (3/6/19)

      installedVersion .setText(selectedValue.installedVersionOpt.getOrElse("N/A"))
      latestVersion    .setText(selectedValue.version)
      minNetLogoVersion.setText(selectedValue.minNetLogoVersion.getOrElse(""))

      nlvPanel.setVisible(numSelected == 1 && !selectedValue.minNetLogoVersion.isEmpty)

      val infoText = if (numSelected != 1) {
        null
      } else {
        if (selectedValue.isVersionRequirementMet(Version.version)) {
          selectedValue.longDescription
        } else {
          loc"""|This version of ${selectedValue.name} can only be used with NetLogo version
                |${selectedValue.minNetLogoVersion.get} or newer.\n\nYou can download the latest version of NetLogo
                |at https://www.netlogo.org/download\n\n${selectedValue.longDescription}"""
        }
      }
      info.setText(infoText)
      info.select(0, 0)

      addToModelButton.setEnabled(!actionIsInProgress && selectedValues.exists(lib => !inModel(lib.codeName)))
      homepageButton.setEnabled(numSelected == 1)

      val homepageToolTip = if (numSelected == 1) selectedValue.homepage.toString else null
      homepageButton.setToolTipText(homepageToolTip)

    } else {
      addToModelButton.setEnabled(false)
      homepageButton.setEnabled(false)

      info.setText("")
      info.select(0, 0)
    }

  }

  private def finishManagement(): Unit = {
    updateSidebar()
    recompile()
    ModelsLibrary.rootNode = None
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
        val message = loc"""|We couldn't download ${lib.downloadURL}.\n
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

  private def containsLib(info: LibraryInfo, text: String): Boolean =
    s"${info.name}${info.shortDescription}".toLowerCase.contains(text.toLowerCase)

  private def inModel(name: String): Boolean = {
    val model: Model = app.getModel

    model.extensions.contains(name) || model.modules.exists(_._1.name == name)
  }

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

    new ProgressDialog(dialog, opName, loc"$opName ${libs.size} $category...", () => libs.forall(fn)).run()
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

      iconLabel.setIcon(statusIcon(value.status, value.codeName))
      nameLabel.setText(value.name)
      descLabel.setText(value.shortDescription)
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

    libraryScroll.setBackground(InterfaceColors.dialogBackground())

    libraryList.syncTheme()

    addToModelButton.syncTheme()
    homepageButton.syncTheme()

    installedVersionLabel.setForeground(InterfaceColors.dialogText())
    latestVersionLabel.setForeground(InterfaceColors.dialogText())
    minNetLogoVersionLabel.setForeground(InterfaceColors.dialogText())

    installedVersion.setForeground(InterfaceColors.dialogText())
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

  private class ProgressDialog(parent: JDialog, title: String, message: String, work: () => Boolean)
    extends JDialog(parent, title, true) {

    private val selected: Array[Int] = libraryList.getSelectedIndices

    private val label = new JLabel(message) with Zoomable {
      setForeground(InterfaceColors.dialogText())
    }

    private val progress = new ProgressBar

    setContentPane(new BoxColumn(Seq(
      new BoxRow(label, BoxAlign.Center),
      new BoxRow(progress, BoxAlign.Center)
    ), 12) {
      setOpaque(true)
      setBackground(InterfaceColors.dialogBackground())
      setBorder(new ZoomableBorder(12, 12, 12, 12))
    })

    setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE)

    pack()

    Positioning.center(this, parent)

    def run(): Boolean = {
      implicit val ec: ExecutionContext = ExecutionContext.global

      actionIsInProgress = true

      val paintTimer = new Timer

      paintTimer.schedule(new TimerTask {
        override def run(): Unit = {
          revalidate()
          repaint()
        }
      }, 16, 16)

      val future = Future[Boolean] {
        work()
      }.andThen(_ => setVisible(false))

      setVisible(true)

      actionIsInProgress = false

      paintTimer.cancel()
      paintTimer.purge()

      manager.reloadMetadata()

      if (future.value.exists(_.getOrElse(false))) {
        libraryList.setSelectedIndices(selected)

        finishManagement()

        true
      } else {
        false
      }
    }
  }

  private class ProgressBar extends JPanel(null) with Transparent with PreferredSize {
    private val start: Long = System.currentTimeMillis

    private val backgroundColor: Color = InterfaceColors.progressBackground()
    private val foregroundColor: Color = InterfaceColors.progressForeground()

    override def getPreferredSize: Dimension =
      new Dimension(zoom(150), zoom(6))

    override def paintComponent(g: Graphics): Unit = {
      val g2d = Utils.initGraphics2D(g)

      val offset = (((System.currentTimeMillis - start) % 2000) / 2000f) * getWidth * 2 - getWidth

      g2d.setPaint(new LinearGradientPaint(offset, getHeight / 2f, getWidth + offset, getHeight / 2f,
                                           Array(0f, 0.5f, 1f),
                                           Array(backgroundColor, foregroundColor, backgroundColor)))
      g2d.fillRoundRect(0, 0, getWidth, getHeight, getHeight, getHeight)
    }
  }
}
