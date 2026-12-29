/*
 * Copyright 2000-2005 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.jetbrains.idea.perforce.changesBrowser;

import consulo.application.progress.ProgressBuilderFactory;
import consulo.localize.LocalizeValue;
import consulo.perforce.localize.PerforceLocalize;
import consulo.platform.base.icon.PlatformIconGroup;
import consulo.project.Project;
import consulo.ui.CheckBox;
import consulo.ui.Component;
import consulo.ui.MessageBoxes;
import consulo.ui.Space;
import consulo.ui.TextBox;
import consulo.ui.UIAccess;
import consulo.ui.annotation.RequiredUIAccess;
import consulo.ui.ex.action.ActionGroup;
import consulo.ui.ex.action.ActionToolbar;
import consulo.ui.ex.action.ActionToolbarFactory;
import consulo.ui.ex.action.AnActionEvent;
import consulo.ui.ex.action.AnActionWithSyncUpdate;
import consulo.ui.ex.action.DumbAwareAction;
import consulo.ui.ex.dialog.ChooseItemsDialogDescriptor;
import consulo.ui.layout.VerticalLayout;
import consulo.ui.util.FormBuilder;
import consulo.util.concurrent.coroutine.Coroutine;
import consulo.util.concurrent.coroutine.step.CodeExecution;
import consulo.util.lang.StringUtil;
import consulo.versionControlSystem.VcsException;
import consulo.versionControlSystem.versionBrowser.ui.StandardVersionFilterComponent;
import org.jetbrains.idea.perforce.perforce.PerforceRunner;
import org.jetbrains.idea.perforce.perforce.connections.P4Connection;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.function.Function;

public class PerforceVersionFilterComponent extends StandardVersionFilterComponent<PerforceChangeBrowserSettings> {
    private interface ValuesLoader {
        List<String> load(PerforceRunner runner) throws VcsException;
    }

    private record LoadedValues(List<String> values, @Nullable VcsException error) {
    }

    /**
     * Fills the field with one of the values the server knows. It can be used as long as the field can be edited.
     */
    private final class BrowseAction extends DumbAwareAction implements AnActionWithSyncUpdate {
        private final TextBox myField;
        private final ValuesLoader myLoader;
        private final LocalizeValue myNotFoundMessage;
        private final LocalizeValue myTitle;
        private final Function<Object, LocalizeValue> myLoadErrorMessage;
        private final ActionToolbar myToolbar;

        // the update of an action does not run on the UI thread, so it cannot ask the field
        private volatile boolean myEnabled;

        @RequiredUIAccess
        private BrowseAction(
            TextBox field,
            ValuesLoader loader,
            LocalizeValue notFoundMessage,
            LocalizeValue title,
            Function<Object, LocalizeValue> loadErrorMessage
        ) {
            super(title, LocalizeValue.empty(), PlatformIconGroup.actionsSearch());
            myField = field;
            myLoader = loader;
            myNotFoundMessage = notFoundMessage;
            myTitle = title;
            myLoadErrorMessage = loadErrorMessage;

            myToolbar = ActionToolbarFactory.getInstance().createActionToolbar(
                "PerforceVersionFilter",
                ActionGroup.newImmutableBuilder().add(this).build(),
                ActionToolbar.Style.INPLACE
            );
            myToolbar.setTargetUIComponent(field);
            field.setSuffixComponent(myToolbar.getUIComponent());
            updateEnabled();
        }

        @RequiredUIAccess
        private void updateEnabled() {
            myEnabled = myField.isEnabled();
            myToolbar.updateActionsAsync();
        }

        @Override
        public void update(AnActionEvent e) {
            e.getPresentation().setEnabled(myEnabled);
        }

        @RequiredUIAccess
        @Override
        public void actionPerformed(AnActionEvent e) {
            browse(myField, myLoader, myNotFoundMessage, myTitle, myLoadErrorMessage);
        }
    }

    private final Project myProject;

    private final CheckBox myUseUserFilter = CheckBox.create(PerforceLocalize.labelBrowseChangesFilterUser());
    private final TextBox myUserField = TextBox.create();
    private final CheckBox myUseClientFilter = CheckBox.create(PerforceLocalize.labelBrowseChangesFilterClient());
    private final TextBox myClientField = TextBox.create();
    private final BrowseAction myBrowseUserAction;
    private final BrowseAction myBrowseClientAction;

    private final VerticalLayout myLayout = VerticalLayout.create(Space.MEDIUM);

    @RequiredUIAccess
    public PerforceVersionFilterComponent(Project project, P4Connection connection, boolean showDateFilter) {
        super(showDateFilter);
        myProject = project;

        addField(myUseUserFilter, myUserField);
        addField(myUseClientFilter, myClientField);

        myBrowseUserAction = new BrowseAction(
            myUserField,
            runner -> runner.getUsers(connection),
            PerforceLocalize.messageTextCannotFindUser(),
            PerforceLocalize.dialogTitleSelectUser(),
            PerforceLocalize::messageTextCannotLoadUsers
        );
        myBrowseClientAction = new BrowseAction(
            myClientField,
            runner -> runner.getClients(connection),
            PerforceLocalize.messageTextCannotFindClient(),
            PerforceLocalize.dialogTitleSelectClient(),
            PerforceLocalize::messageTextCannotLoadClients
        );
        // after the listeners of addField(), which enable the fields
        myUseUserFilter.addValueListener(event -> myBrowseUserAction.updateEnabled());
        myUseClientFilter.addValueListener(event -> myBrowseClientAction.updateEnabled());

        myLayout.add(
            FormBuilder.create()
                .addLabeled(myUseUserFilter, myUserField)
                .addLabeled(myUseClientFilter, myClientField)
                .build()
        );
        myLayout.add(getStandardComponent());
    }

    @RequiredUIAccess
    @Override
    public void updateEnabledControls() {
        super.updateEnabledControls();
        myBrowseUserAction.updateEnabled();
        myBrowseClientAction.updateEnabled();
    }

    /**
     * Loads the available values under a progress, the p4 command is not run on the UI thread, and lets the user choose one.
     */
    @RequiredUIAccess
    private void browse(
        TextBox field,
        ValuesLoader loader,
        LocalizeValue notFoundMessage,
        LocalizeValue title,
        Function<Object, LocalizeValue> loadErrorMessage
    ) {
        UIAccess uiAccess = UIAccess.current();
        myProject.getApplication()
            .getInstance(ProgressBuilderFactory.class)
            .newProgressBuilder(myProject, title)
            .cancelable()
            .modal()
            .parent(field)
            .execute(uiAccess, () -> Coroutine.first(CodeExecution.<Object, LoadedValues>supply(() -> load(loader))))
            .whenCompleteAsync(
                (loaded, error) -> {
                    // cancelled
                    if (error != null || loaded == null) {
                        return;
                    }

                    VcsException loadError = loaded.error();
                    if (loadError != null) {
                        String message = StringUtil.notNullize(loadError.getLocalizedMessage());
                        MessageBoxes.okError(loadErrorMessage.apply(message)).title(title).showAsync(field);
                    }
                    else if (loaded.values().isEmpty()) {
                        MessageBoxes.okInfo(notFoundMessage).title(title).showAsync(field);
                    }
                    else {
                        choose(field, title, loaded.values());
                    }
                },
                uiAccess
            );
    }

    private LoadedValues load(ValuesLoader loader) {
        try {
            return new LoadedValues(loader.load(PerforceRunner.getInstance(myProject)), null);
        }
        catch (VcsException e) {
            return new LoadedValues(List.of(), e);
        }
    }

    @RequiredUIAccess
    private static void choose(TextBox field, LocalizeValue title, List<String> values) {
        String current = StringUtil.notNullize(field.getValue());
        ChooseItemsDialogDescriptor.showAsync(
            field,
            title,
            LocalizeValue.empty(),
            values,
            (value, presentation) -> presentation.append(value),
            false,
            List.of(values.contains(current) ? current : values.getFirst())
        ).whenComplete((chosen, error) -> {
            if (error == null && !chosen.isEmpty()) {
                field.setValue(chosen.getFirst());
            }
        });
    }

    @Override
    @RequiredUIAccess
    protected void initValues(PerforceChangeBrowserSettings settings) {
        super.initValues(settings);
        myUseClientFilter.setValue(settings.USE_CLIENT_FILTER, false);
        myUseUserFilter.setValue(settings.USE_USER_FILTER, false);
        myClientField.setValue(StringUtil.notNullize(settings.CLIENT), false);
        myUserField.setValue(StringUtil.notNullize(settings.USER), false);
    }

    @Override
    @RequiredUIAccess
    protected void saveValues(PerforceChangeBrowserSettings settings) {
        super.saveValues(settings);

        settings.USE_CLIENT_FILTER = myUseClientFilter.getValueOrError();
        settings.USE_USER_FILTER = myUseUserFilter.getValueOrError();

        settings.CLIENT = StringUtil.notNullize(myClientField.getValue());
        settings.USER = StringUtil.notNullize(myUserField.getValue());
    }

    @Override
    public Component getComponent() {
        return myLayout;
    }
}
