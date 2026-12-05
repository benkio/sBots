package com.benkio.replieseditor.ui.components.page

import com.benkio.replieseditor.app.RepliesEditorController
import com.benkio.replieseditor.ui.components.replies.RepliesGrid
import com.raquo.laminar.api.L.*
import org.scalajs.dom

object AppPage {

  def render(controller: RepliesEditorController): Div = {
    val isDirty = Var(false)
    div(
      onMountCallback(_ => controller.init()),
      // Ask for confirmation before closing/reloading the tab while there are unsaved changes.
      controller.dirty --> isDirty.writer,
      windowEvents(_.onBeforeUnload) --> Observer[dom.BeforeUnloadEvent] { event =>
        if isDirty.now() then {
          event.preventDefault()
          event.returnValue = ""
        }
      },
      TopBar.render(
        bots = controller.bots,
        selectedBotId = controller.selectedBotId,
        dirty = controller.dirty,
        onBotSelected = controller.selectBot,
        onReload = controller.reloadSelectedBot,
        onToggleFilters = controller.toggleFilters,
        onAddNew = controller.addNewReplyAtCurrentPageTop,
        addDisabled = controller.addDisabled,
        onSave = controller.commit
      ),
      FiltersPanel.render(
        isOpen = controller.filtersOpen,
        filterText = controller.filterText,
        isLoading = controller.isLoading,
        onFilterTextChange = controller.setFilterText
      ),
      StatusBar.render(controller.status),
      PaginationBar.render(
        pageSize = controller.pageSize,
        isLoading = controller.isLoading,
        canPrev = controller.canPrev,
        canNext = controller.canNext,
        label = controller.pageLabel,
        onPrev = controller.requestPrevPage,
        onNext = controller.requestNextPage,
        onPageSizeChange = controller.setPageSize
      ),
      RepliesGrid.render(
        entries = controller.entries,
        allowedFiles = controller.allowedFiles,
        onDelete = controller.deleteEntry,
        onAddFileReply = controller.addFileReplyItem,
        onAddTextReply = controller.addTextReplyItem,
        onReplyValueChange = controller.setReplyItemValue,
        onRemoveReplyItem = controller.removeReplyItem,
        onAddTrigger = controller.addTrigger,
        onRemoveTrigger = controller.removeTrigger,
        onTriggerKindChange = controller.setTriggerKind,
        onTriggerValueChange = controller.setTriggerValue,
        onTriggerRegexLengthChange = controller.setTriggerRegexLength
      )
    )
  }
}
