// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.editor

import java.awt.{ Color, EventQueue, Font, Point }
import java.awt.event.{ ActionEvent, KeyEvent, MouseAdapter, MouseEvent, TextListener }
import java.util.{ Base64, Locale }

import javafx.application.Platform
import javafx.beans.value.ChangeListener
import javafx.beans.value.ObservableValue
import javafx.concurrent.Worker.State
import javafx.embed.swing.JFXPanel
import javafx.scene.input.ScrollEvent
import javafx.scene.Scene
import javafx.scene.web.{ WebEngine, WebView }

import javax.swing.AbstractAction

import netscape.javascript.JSObject

import org.nlogo.core.{ BreedIdentifierHandler, ColorConstants, I18N, Keywords, NetLogoCore, Program }
import org.nlogo.editor.MouseQuickHelpAction
import org.nlogo.swing.{ ClipboardUtils, Menu, MenuItem, PopupMenu, ScrollableTextComponent, UserAction, Zoomable },
  UserAction.{ EditCategory, EditClipboardGroup, EditFoldGroup, EditFoldSubcategory, EditFormatGroup,
               EditSelectionGroup, EditUndoGroup, KeyBindings, MenuAction }
import org.nlogo.theme.{ InterfaceColors, ThemeSync }

import scala.collection.mutable.Buffer
import scala.concurrent.{ Await, ExecutionContext, Promise }
import scala.concurrent.duration.{ Duration, SECONDS }
import scala.util.Try

class AdvancedEditorArea(configuration: EditorConfiguration)
  extends JFXPanel with AbstractEditorArea with ScrollableTextComponent with Zoomable with ThemeSync {

  private implicit val prefix: I18N.Prefix = I18N.Prefix("menu.edit")

  private implicit val ec: ExecutionContext = ExecutionContext.global

  private val bridge = new Bridge

  private var webView: Option[WebView] = None
  private var webEngine: Option[WebEngine] = None

  private val engineReady = Promise[Unit]()

  private var currentText = ""

  private var refreshText = false

  private lazy val textListeners = Buffer[TextListener]()

  private val undoAction: MenuAction = {
    new AbstractAction(I18N.gui("undo")) with MenuAction {
      category = EditCategory
      group = EditUndoGroup
      accelerator = KeyBindings.keystroke('Z', withMenu = true)
      mnemonic = 'U'

      override def actionPerformed(e: ActionEvent): Unit = {
        runInWeb("window.undo()")
      }
    }
  }

  private val redoAction: MenuAction = {
    new AbstractAction(I18N.gui("redo")) with MenuAction {
      category = EditCategory
      group = EditUndoGroup
      accelerator = KeyBindings.keystroke('Y', withMenu = true)
      mnemonic = 'R'

      override def actionPerformed(e: ActionEvent): Unit = {
        runInWeb("window.redo()")
      }
    }
  }

  private val copyAction: MenuAction = {
    new AbstractAction(I18N.gui("copy")) with MenuAction {
      category = EditCategory
      group = EditClipboardGroup
      accelerator = KeyBindings.keystroke('C', withMenu = true)
      mnemonic = 'C'

      override def actionPerformed(e: ActionEvent): Unit = {
        runInWeb("window.copy(window.view)")
      }
    }
  }

  private val cutAction: MenuAction = {
    new AbstractAction(I18N.gui("cut")) with MenuAction {
      category = EditCategory
      group = EditClipboardGroup
      accelerator = KeyBindings.keystroke('X', withMenu = true)
      mnemonic = 'T'

      override def actionPerformed(e: ActionEvent): Unit = {
        runInWeb("window.cut(window.view)")
      }
    }
  }

  private val pasteAction: MenuAction = {
    new AbstractAction(I18N.gui("paste")) with MenuAction {
      category = EditCategory
      group = EditClipboardGroup
      accelerator = KeyBindings.keystroke('V', withMenu = true)
      mnemonic = 'P'

      override def actionPerformed(e: ActionEvent): Unit = {
        runInWeb("window.paste(window.view)")
      }
    }
  }

  private val deleteAction: MenuAction = {
    new AbstractAction(I18N.gui("delete")) with MenuAction {
      category = EditCategory
      group = EditClipboardGroup
      accelerator = KeyBindings.keystroke(KeyEvent.VK_DELETE)
      mnemonic = 'D'

      override def actionPerformed(e: ActionEvent): Unit = {
        replaceSelection("")
      }
    }
  }

  private val selectAllAction: MenuAction = {
    new AbstractAction(I18N.gui("selectAll")) with MenuAction {
      category = EditCategory
      group = EditSelectionGroup
      accelerator = KeyBindings.keystroke('A', withMenu = true)
      mnemonic = 'A'

      override def actionPerformed(e: ActionEvent): Unit = {
        runInWeb("window.selectAll()")
      }
    }
  }

  private val toggleCommentsAction: MenuAction = {
    new AbstractAction(s"${I18N.gui("comment")} / ${I18N.gui("uncomment")}")
      with MenuAction {

      category = EditCategory
      group = EditFormatGroup
      accelerator = KeyBindings.keystroke(KeyEvent.VK_SEMICOLON, withMenu = true)
      mnemonic = 'M'

      override def actionPerformed(e: ActionEvent): Unit = {
        runInWeb("window.toggleComments(window.view)")
      }
    }
  }

  private val shiftLeftAction: MenuAction = {
    new AbstractAction(I18N.gui("shiftLeft")) with MenuAction {
      category = EditCategory
      group = EditFormatGroup
      accelerator = KeyBindings.keystroke(KeyEvent.VK_OPEN_BRACKET, withMenu = true)
      mnemonic = 'S'

      override def actionPerformed(e: ActionEvent): Unit = {
        runInWeb("window.shiftLeft()")
      }
    }
  }

  private val shiftRightAction: MenuAction = {
    new AbstractAction(I18N.gui("shiftRight")) with MenuAction {
      category = EditCategory
      group = EditFormatGroup
      accelerator = KeyBindings.keystroke(KeyEvent.VK_CLOSE_BRACKET, withMenu = true)
      mnemonic = 'H'

      override def actionPerformed(e: ActionEvent): Unit = {
        runInWeb("window.shiftRight()")
      }
    }
  }

  private val foldSelectedAction: MenuAction = {
    new AbstractAction(I18N.gui("foldSelected")) with MenuAction {
      category = EditCategory
      subcategory = EditFoldSubcategory
      group = EditFoldGroup
      accelerator = KeyBindings.keystroke(KeyEvent.VK_OPEN_BRACKET, withMenu = true, withShift = true)
      mnemonic = 'C'

      override def actionPerformed(e: ActionEvent): Unit = {
        runInWeb("window.foldSelected()")
      }
    }
  }

  private val unfoldSelectedAction: MenuAction = {
    new AbstractAction(I18N.gui("unfoldSelected")) with MenuAction {
      category = EditCategory
      subcategory = EditFoldSubcategory
      group = EditFoldGroup
      accelerator = KeyBindings.keystroke(KeyEvent.VK_CLOSE_BRACKET, withMenu = true, withShift = true)
      mnemonic = 'E'

      override def actionPerformed(e: ActionEvent): Unit = {
        runInWeb("window.unfoldSelected()")
      }
    }
  }

  private val foldAllAction: MenuAction = {
    new AbstractAction(I18N.gui("foldAll")) with MenuAction {
      category = EditCategory
      subcategory = EditFoldSubcategory
      group = EditFoldGroup
      accelerator = KeyBindings.keystroke(KeyEvent.VK_OPEN_BRACKET, withMenu = true, withAlt = true)
      mnemonic = 'A'
      mnemonicIndex = 9

      override def actionPerformed(e: ActionEvent): Unit = {
        runInWeb("window.foldAll()")
      }
    }
  }

  private val unfoldAllAction: MenuAction = {
    new AbstractAction(I18N.gui("unfoldAll")) with MenuAction {
      category = EditCategory
      subcategory = EditFoldSubcategory
      group = EditFoldGroup
      accelerator = KeyBindings.keystroke(KeyEvent.VK_CLOSE_BRACKET, withMenu = true, withAlt = true)
      mnemonic = 'F'

      override def actionPerformed(e: ActionEvent): Unit = {
        runInWeb("window.unfoldAll()")
      }
    }
  }

  private val quickHelpAction = new MouseQuickHelpAction(configuration.colorizer)
  private val showUsageAction = new ShowUsageAction(this, configuration.colorizer)
  private val jumpToDeclarationAction = new JumpToDeclarationAction(this)

  val activeMenuActions: Seq[MenuAction] = {
    Seq(
      undoAction,
      redoAction,
      copyAction,
      cutAction,
      pasteAction,
      deleteAction,
      selectAllAction,
      toggleCommentsAction,
      shiftLeftAction,
      shiftRightAction,
      showUsageAction,
      jumpToDeclarationAction,
      foldSelectedAction,
      unfoldSelectedAction,
      foldAllAction,
      unfoldAllAction
    )
  }

  private val menuKeyMask: Int = getToolkit.getMenuShortcutKeyMaskEx

  configuration.configureAdvancedEditorArea(this)

  quickHelpAction.install(this)
  jumpToDeclarationAction.install(this)

  addMouseListener(new MouseAdapter {
    override def mousePressed(e: MouseEvent): Unit = {
      if (e.isPopupTrigger)
        showPopup(e.getPoint)
    }

    override def mouseReleased(e: MouseEvent): Unit = {
      if (e.isPopupTrigger)
        showPopup(e.getPoint)
    }
  })

  Platform.runLater(() => {
    val view = new WebView

    view.setContextMenuEnabled(false)
    view.setFontScale(0.75)

    webView = Some(view)

    val engine = view.getEngine

    engine.getLoadWorker.stateProperty.addListener(new ChangeListener[State] {
      override def changed(ov: ObservableValue[? <: State], oldState: State, newState: State): Unit = {
        if (newState == State.SUCCEEDED) {
          engine.executeScript("window").asInstanceOf[JSObject].setMember("bridge", bridge)

          webEngine = Some(engine)

          engineReady.success({})
        }
      }
    })

    view.addEventFilter(ScrollEvent.SCROLL, event => {
      webEngine.foreach(_.executeScript(
        if (event.isShiftDown) {
          s"window.doScroll(${event.getX}, ${event.getY}, ${-event.getDeltaY}, 0)"
        } else {
          s"window.doScroll(${event.getX}, ${event.getY}, 0, ${-event.getDeltaY})"
        }
      ))

      event.consume()
    })

    setScene(new Scene(view))

    engine.load(getClass.getResource("/codetab/index.html").toExternalForm)
  })

  setCoreProgram(false)

  def showPopup(point: Point): Unit = {
    new PopupMenu(this) {
      add(new MenuItem(undoAction))
      add(new MenuItem(redoAction))

      addSeparator()

      add(new MenuItem(cutAction))
      add(new MenuItem(copyAction))
      add(new MenuItem(pasteAction))
      add(new MenuItem(deleteAction))

      addSeparator()

      add(new MenuItem(selectAllAction))

      addSeparator()

      add(new Menu(I18N.gui("folding")) {
        setMnemonic(KeyEvent.VK_O)

        add(new MenuItem(foldSelectedAction))
        add(new MenuItem(unfoldSelectedAction))
        add(new MenuItem(foldAllAction))
        add(new MenuItem(unfoldAllAction))
      })

      addSeparator()

      add(new MenuItem(quickHelpAction))
      add(new MenuItem(toggleCommentsAction))
      add(new MenuItem(shiftLeftAction))
      add(new MenuItem(shiftRightAction))
      add(new MenuItem(showUsageAction))
      add(new MenuItem(jumpToDeclarationAction))
    }.show(this, point.x, point.y)
  }

  override def processKeyEvent(e: KeyEvent): Unit = {
    if ((e.getModifiersEx & menuKeyMask) == menuKeyMask && e.isShiftDown) {
      e.getKeyCode match {
        case KeyEvent.VK_OPEN_BRACKET =>
          runInWeb("window.foldSelected()")

        case KeyEvent.VK_CLOSE_BRACKET =>
          runInWeb("window.unfoldSelected()")

        case _ =>
          super.processKeyEvent(e)
      }
    } else {
      super.processKeyEvent(e)
    }
  }

  override def requestFocus(): Unit = {
    super.requestFocus()

    runInWeb("window.view.focus()")
  }

  override def isEditable: Boolean =
    getWebValue("window.isEditable()", true)

  def setEditable(editable: Boolean): Unit = {
    runInWeb(s"window.setEditable($editable)")
  }

  override def setSelection(value: Boolean): Unit = {}

  override def setIndenter(smart: Boolean): Unit = {
    runInWeb(s"window.setIndenter($smart)")
  }

  def lineNumbersVisible: Boolean =
    getWebValue("window.getLineNumbers()", true)

  def setLineNumbersVisible(visible: Boolean): Unit = {
    runInWeb(s"window.setLineNumbers($visible)")
  }

  def setCompleteOnType(enabled: Boolean): Unit = {
    runInWeb(s"window.setCompleteOnType($enabled)")
  }

  def refresh(): Unit = {
    runInWeb("window.refreshText()");
  }

  override def setText(text: String): Unit = {
    webEngine synchronized {
      currentText = text

      refreshText = false
    }

    runInWeb(s"window.setText('${Base64.getEncoder.encodeToString(text.getBytes)}')")
  }

  override def getText: String = {
    webEngine synchronized {
      if (refreshText) {
        currentText = new String(Base64.getDecoder.decode(getWebValue("window.getText()", "")))

        refreshText = false
      }

      currentText
    }
  }

  override def getSelectedText: String =
    new String(Base64.getDecoder.decode(getWebValue("window.getSelectedText()", "")))

  override def getSelectionStart: Int =
    getWebValue("window.getSelectionStart()", 0)

  override def getSelectionEnd: Int =
    getWebValue("window.getSelectionEnd()", 0)

  override def getTokenAtCaret: Option[String] =
    Option(getWebValue("window.getTokenAtCaret()", "")).filter(_.nonEmpty)

  def getLinesForOffsets(offsets: Seq[Int]): Seq[Line] = {
    val function = s"window.getLinesForOffsets(${offsets.mkString("[", ",", "]")})"
    val lines = Promise[Seq[Line]]()

    Platform.runLater(() => {
      lines.success(webEngine.fold(Seq())(_.executeScript(function) match {
        case obj: JSObject =>
          (0 until obj.getMember("length").asInstanceOf[Int]).map { i =>
            val line: JSObject = obj.getSlot(i).asInstanceOf[JSObject]

            Line(line.getMember("number").asInstanceOf[Int], line.getMember("text").asInstanceOf[String].trim)
          }
      }))
    })

    Try(Await.result(lines.future, Duration(1, SECONDS))).getOrElse(Seq())
  }

  override def select(start: Int, end: Int): Unit = {
    runInWeb(s"window.select($start, $end)")
  }

  override def selectNormal(): Unit = {
    runInWeb("window.clearError()")
  }

  override def selectError(start: Int, end: Int): Unit = {
    runInWeb(s"window.setError($start, $end)")

    select(start, end)
  }

  override def replaceSelection(text: String): Unit = {
    runInWeb(s"window.replaceSelection('$text')")
  }

  override def getCaretPosition: Int =
    getWebValue("window.getCaretPosition()", 0)

  def getCaretX: Int =
    getWebValue("window.getCaretX()", 0)

  def getCaretY: Int =
    getWebValue("window.getCaretY()", 0)

  override def setFont(font: Font): Unit = {
    super.setFont(font)

    runInWeb(s"window.setFont('${font.getFamily}')")
  }

  override def addTextListener(listener: TextListener): Unit = {
    textListeners += listener
  }

  override def scrollTo(index: Int): Unit = {}

  private def format(names: Seq[String]): String =
    names.map(name => s"\"${name.toLowerCase(Locale.US)}\"").mkString("[", ",", "]")

  def setCoreProgram(module: Boolean): Unit = {
    val keywords: String = {
      if (module) {
        format(Seq("import", "export"))
      } else {
        format(Keywords.keywords.toSeq :+ "breed")
      }
    }

    val constants: String = format(ColorConstants.ColorNames.toSeq ++
                                   Seq("grey", "false", "true", "nobody", "e", "pi"))

    val commands: String = format(NetLogoCore.tokenMapper.allCommandNames.filterNot(_.startsWith("__")).toSeq)
    val reporters: String = format(NetLogoCore.tokenMapper.allReporterNames.filterNot(_.startsWith("__")).toSeq)

    runInWeb(s"""window.setCoreProgram({
                   keywords: $keywords,
                   constants: $constants,
                   commands: $commands,
                   reporters: $reporters
                 })""")
  }

  def setProgram(program: Program, commandProcs: Seq[String], reporterProcs: Seq[String],
                 extensionCommands: Seq[String], extensionReporters: Seq[String],
                 imports: Seq[(String, String)], extensions: Seq[(String, String)]): Unit = {
    val turtleKeywords: Seq[String] = program.breeds.keys.map(name => s"$name-own").toSeq
    val linkKeywords: Seq[String] = program.linkBreeds.keys.map(name => s"$name-own").toSeq

    val keywords: String = format(turtleKeywords ++ linkKeywords)
    val globals: String = format(program.globals)

    val breedsOwn: Seq[String] = program.breeds.values.flatMap(_.owns).toSeq
    val linkBreedsOwn: Seq[String] = program.linkBreeds.values.flatMap(_.owns).toSeq

    val variables: String = format(program.turtlesOwn ++ program.patchesOwn ++ program.linksOwn ++
                                   breedsOwn ++ linkBreedsOwn)

    val breedReporters: Seq[String] = (program.breeds.values ++ program.linkBreeds.values).flatMap { breed =>
      Seq(breed.name, breed.singular)
    }.toSeq

    val turtleCommands: Seq[String] = program.breeds.values.flatMap(BreedIdentifierHandler.breedCommands).toSeq
    val turtleReporters: Seq[String] = program.breeds.values.flatMap(BreedIdentifierHandler.breedReporters).toSeq

    val linkCommands: Seq[String] = program.linkBreeds.values.flatMap(BreedIdentifierHandler.breedCommands).toSeq
    val linkReporters: Seq[String] = program.linkBreeds.values.flatMap(BreedIdentifierHandler.breedReporters).toSeq

    val commands: String = format(extensionCommands ++ turtleCommands ++ linkCommands ++ commandProcs)
    val reporters: String = format(extensionReporters ++ breedReporters ++ turtleReporters ++ linkReporters ++
                                   reporterProcs)

    val importMap: String = imports.map((name, path) => s"[\"${name.toLowerCase}\",\"$path\"]").mkString("[", ",", "]")

    val extensionMap: String = extensions.map { (name, path) =>
      s"[\"${name.toLowerCase}\",\"$path\"]"
    }.mkString("[", ",", "]")

    runInWeb(s"""window.setCompiledProgram({
                   keywords: $keywords,
                   globals: $globals,
                   variables: $variables,
                   commands: $commands,
                   reporters: $reporters,
                   imports: $importMap,
                   extensions: $extensionMap
                 })""")
  }

  def unsetProgram(): Unit = {
    runInWeb(s"""window.setCompiledProgram({
                   keywords: [],
                   globals: [],
                   variables: [],
                   commands: [],
                   reporters: [],
                   imports: [],
                   extensions: []
                 })""")
  }

  private def runInWeb(function: String): Unit = {
    engineReady.future.foreach { _ =>
      Platform.runLater(() => {
        webEngine.foreach(_.executeScript(function))
      })
    }
  }

  private def getWebValue[T](function: String, default: T): T = {
    val value = Promise[T]()

    Platform.runLater(() => {
      value.success(webEngine.fold(default)(_.executeScript(function).asInstanceOf[T]))
    })

    Try(Await.result(value.future, Duration(1, SECONDS))).getOrElse(default)
  }

  private def colorString(color: Color): String =
    s"rgba(${color.getRed}, ${color.getGreen}, ${color.getBlue}, ${color.getAlpha / 255f})"

  override def zoomComponent(): Unit = {
    Platform.runLater(() => {
      webView.foreach(_.setZoom(getZoomFactor))
    })
  }

  override def syncTheme(): Unit = {
    runInWeb(s"""window.syncTheme({
      |  background: "${colorString(InterfaceColors.codeBackground())}",
      |  popupBackground: "${colorString(InterfaceColors.menuBackground())}",
      |  gutterBorder: "${colorString(InterfaceColors.codeSeparator())}",
      |  scrollBarBackground: "${colorString(InterfaceColors.scrollBarBackground())}",
      |  scrollBarForeground: "${colorString(InterfaceColors.scrollBarForeground())}",
      |  scrollBarForegroundHover: "${colorString(InterfaceColors.scrollBarForegroundHover())}",
      |  caret: "${colorString(InterfaceColors.textAreaText())}",
      |  lineHighlight: "${colorString(InterfaceColors.codeLineHighlight())}",
      |  selection: "${colorString(InterfaceColors.codeSelection())}",
      |  default: "${colorString(InterfaceColors.defaultColor())}",
      |  comment: "${colorString(InterfaceColors.commentColor())}",
      |  constant: "${colorString(InterfaceColors.constantColor())}",
      |  keyword: "${colorString(InterfaceColors.keywordColor())}",
      |  command: "${colorString(InterfaceColors.commandColor())}",
      |  reporter: "${colorString(InterfaceColors.reporterColor())}",
      |  variable: "${colorString(InterfaceColors.variableColor())}",
      |  errorHighlight: "${colorString(InterfaceColors.errorHighlight())}"
      })""".stripMargin)
  }

  private class Bridge {
    def log(message: String): Unit = {
      println(message)
    }

    def textUpdated(overwriting: Boolean, canUndo: Boolean, canRedo: Boolean): Unit = {
      webEngine synchronized {
        refreshText = true
      }

      undoAction.setEnabled(canUndo)
      redoAction.setEnabled(canRedo)

      if (!overwriting) {
        EventQueue.invokeLater(() => {
          textListeners.foreach(_.textValueChanged(null))
        })
      }
    }

    def writeClipboard(text: String): Unit = {
      webEngine synchronized {
        ClipboardUtils.writeString(text)
      }
    }

    def readClipboard(): String = {
      webEngine synchronized {
        ClipboardUtils.readString()
      }
    }

    def jumpToDeclaration(): Unit = {
      EventQueue.invokeLater(() => {
        jumpToDeclarationAction.actionPerformed(null)
      })
    }
  }
}

case class Line(number: Int, text: String)
