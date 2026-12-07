import SwiftUI
import UniformTypeIdentifiers

struct ImportStep: View {
    @ObservedObject var viewModel: OnboardingViewModel
    @ObservedObject private var themeManager = ThemeManager.shared
    @State private var showingPicker = false
    @State private var document: StatementDocument?
    @State private var showingBankSmsSetup = false

    var body: some View {
        VStack(spacing: AppSpacing.xl) {
            Spacer()

            Image(systemName: "doc.text.magnifyingglass")
                .font(.system(size: 60))
                .foregroundColor(themeManager.accentColor)

            VStack(spacing: AppSpacing.sm) {
                Text("Import your bank statement")
                    .font(AppTypography.title)
                    .multilineTextAlignment(.center)

                Text("Preview and import transactions from a PDF, CSV or Excel file.")
                    .font(AppTypography.body)
                    .foregroundColor(.secondary)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, AppSpacing.lg)
            }

            if let result = viewModel.importResult {
                HStack(spacing: AppSpacing.sm) {
                    Image(systemName: result.didImport ? "checkmark.circle.fill" : "exclamationmark.triangle.fill")
                        .foregroundColor(result.didImport ? .green : .orange)
                    Text(result.message)
                        .font(AppTypography.body)
                        .foregroundColor(.secondary)
                }
                .padding()
                .background(
                    RoundedRectangle(cornerRadius: AppCornerRadius.medium)
                        .fill(Color(.secondarySystemBackground))
                )
                .padding(.horizontal, AppSpacing.lg)
            }

            Button {
                showingPicker = true
            } label: {
                Label("Choose Statement", systemImage: "doc.badge.plus")
                    .font(AppTypography.headline)
                    .foregroundColor(themeManager.onAccentColor)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, AppSpacing.md)
                    .background(themeManager.accentColor)
                    .cornerRadius(AppCornerRadius.medium)
            }
            .padding(.horizontal, AppSpacing.xl)

            // The setup lives in Settings; a new user would not know to look there.
            Button("Add bank texts automatically") { showingBankSmsSetup = true }
                .font(AppTypography.body)
                .foregroundColor(themeManager.accentColor)

            Spacer()
            Spacer()
        }
        .padding(AppSpacing.lg)
        .fileImporter(isPresented: $showingPicker, allowedContentTypes: StatementDocument.contentTypes) { result in
            switch result {
            case .success(let url): document = StatementDocument(url: url)
            case .failure: viewModel.importResult = .fileUnavailable
            }
        }
        .sheet(isPresented: $showingBankSmsSetup) {
            NavigationStack {
                BankSmsSetupScreen()
                    .toolbar {
                        ToolbarItem(placement: .confirmationAction) {
                            Button("Done") { showingBankSmsSetup = false }
                        }
                    }
            }
        }
        .sheet(item: $document) { document in
            StatementImportFlow(document: document) { viewModel.importResult = .imported($0) }
        }
    }
}

struct ImportStep_Previews: PreviewProvider {
    static var previews: some View {
        ImportStep(viewModel: OnboardingViewModel())
    }
}
