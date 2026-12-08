/*
 * Copyright (c) 2010-2026 Contributors to the openHAB project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.openhab.core.model.lsp.internal;

import java.util.List;

import org.eclipse.emf.common.util.URI;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.lsp4j.DidChangeWorkspaceFoldersParams;
import org.eclipse.lsp4j.TextDocumentContentChangeEvent;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.eclipse.xtext.ide.server.BuildManager.Buildable;
import org.eclipse.xtext.ide.server.Document;
import org.eclipse.xtext.ide.server.WorkspaceManager;
import org.eclipse.xtext.resource.XtextResource;
import org.eclipse.xtext.util.CancelIndicator;
import org.eclipse.xtext.validation.Issue;
import org.eclipse.xtext.xbase.lib.Procedures.Procedure2;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.inject.Inject;

/**
 * Workspace manager that limits the documents and workspace folders of one client. The client is disconnected when it
 * goes over a limit, since refusing a change alone would leave its view of the documents out of date. Its documents
 * keep their text out of exception messages, which end up in the log.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class LimitedWorkspaceManager extends WorkspaceManager {

    // The workspace folders of a client are only its names for the config folder, so it never needs many.
    static final int MAX_WORKSPACE_FOLDERS = 64;
    // Each change copies the whole text, and editors send about one change per cursor or replaced match, so a
    // didChange may make the server copy at most this many characters.
    static final long MAX_COPIED_TEXT = 64L * 1024 * 1024;

    private final Logger logger = LoggerFactory.getLogger(LimitedWorkspaceManager.class);
    private final ClientSession session;

    // Only changed by write requests, which Xtext runs one after the other.
    private long textLength;

    @Inject
    public LimitedWorkspaceManager(ClientSession session) {
        this.session = session;
    }

    @Override
    public void initialize(@NonNullByDefault({}) List<WorkspaceFolder> workspaceFolders,
            @NonNullByDefault({}) Procedure2<? super URI, ? super Iterable<Issue>> issueAcceptor,
            @NonNullByDefault({}) CancelIndicator cancelIndicator) {
        if (workspaceFolders.size() > MAX_WORKSPACE_FOLDERS) {
            session.disconnect("it sent too many workspace folders");
            return;
        }
        super.initialize(workspaceFolders, issueAcceptor, cancelIndicator);
    }

    @Override
    public void didChangeWorkspaceFolders(@NonNullByDefault({}) DidChangeWorkspaceFoldersParams params,
            @NonNullByDefault({}) CancelIndicator cancelIndicator) {
        super.didChangeWorkspaceFolders(params, cancelIndicator);
        if (getWorkspaceFolders().size() > MAX_WORKSPACE_FOLDERS) {
            session.disconnect("it sent too many workspace folders");
        }
    }

    @Override
    public @NonNullByDefault({}) Buildable didOpen(URI uri, Integer version, String contents) {
        Document previous = getOpenDocuments().get(uri);
        int documents = getOpenDocuments().size() + (previous == null ? 1 : 0);
        long newTextLength = textLength - length(previous) + contents.length();
        if (exceedsLimits(documents, newTextLength)) {
            return Buildable.NO_BUILD;
        }
        textLength = newTextLength;
        // Does what Xtext's own method does, with a document that keeps its text out of exception messages.
        getOpenDocuments().put(uri, new Document(version, contents, false));
        return didChangeFiles(List.of(uri), List.of());
    }

    @Override
    protected @NonNullByDefault({}) Document getDocument(XtextResource resource) {
        Document document = getOpenDocuments().get(resource.getURI());
        return document != null ? document : new Document(1, resource.getParseResult().getRootNode().getText(), false);
    }

    @Override
    public @NonNullByDefault({}) Buildable didChangeTextDocumentContent(URI uri, Integer version,
            Iterable<TextDocumentContentChangeEvent> changes) {
        Document previous = getOpenDocuments().get(uri);
        if (previous == null) {
            // Xtext would log an error, which a client could repeat as often as it likes.
            logger.debug("Ignoring a change of {}, which is not open", uri);
            return Buildable.NO_BUILD;
        }
        // The text can grow with every change, so its longest possible length is counted for each one.
        long maxLength = length(previous);
        long count = 0;
        for (TextDocumentContentChangeEvent change : changes) {
            String text = change.getText();
            maxLength += text == null ? 0 : text.length();
            if (++count * maxLength > MAX_COPIED_TEXT) {
                session.disconnect("it sent too many changes at once");
                return Buildable.NO_BUILD;
            }
        }
        Document changed = previous.applyTextDocumentChanges(changes);
        long newTextLength = textLength - length(previous) + length(changed);
        if (exceedsLimits(getOpenDocuments().size(), newTextLength)) {
            return Buildable.NO_BUILD;
        }
        textLength = newTextLength;
        // Does what Xtext's own method does, without applying the changes a second time.
        getOpenDocuments().put(uri, changed);
        return didChangeFiles(List.of(uri), List.of());
    }

    @Override
    public @NonNullByDefault({}) Buildable didClose(URI uri) {
        textLength -= length(getOpenDocuments().get(uri));
        return super.didClose(uri);
    }

    private boolean exceedsLimits(int documents, long newTextLength) {
        ClientLimits limits = session.limits();
        if (documents > limits.maxOpenDocuments() || newTextLength > limits.maxDocumentText()) {
            session.disconnect("it has more than " + limits.maxOpenDocuments() + " documents or "
                    + limits.maxDocumentText() + " characters open");
            return true;
        }
        return false;
    }

    private static long length(@Nullable Document document) {
        return document == null ? 0 : document.getContents().length();
    }
}
