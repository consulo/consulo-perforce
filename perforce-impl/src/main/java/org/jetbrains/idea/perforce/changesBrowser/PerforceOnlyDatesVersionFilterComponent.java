// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the MIT license (see NOTICE.txt).
package org.jetbrains.idea.perforce.changesBrowser;

import consulo.ui.Component;
import consulo.ui.annotation.RequiredUIAccess;
import consulo.versionControlSystem.versionBrowser.ui.StandardVersionFilterComponent;

public class PerforceOnlyDatesVersionFilterComponent extends StandardVersionFilterComponent<PerforceChangeBrowserSettings> {
    @RequiredUIAccess
    public PerforceOnlyDatesVersionFilterComponent(boolean showDateFilter) {
        super(showDateFilter);
        disableVersionNumbers();
    }

    @Override
    public Component getComponent() {
        return getStandardComponent();
    }
}
