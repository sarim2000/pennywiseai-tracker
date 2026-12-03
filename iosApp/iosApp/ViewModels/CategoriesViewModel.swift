import Foundation
import Shared

@MainActor
class CategoriesViewModel: ObservableObject {
    let facade: PennyWiseSharedFacade

    @Published var categories: [SharedCategoryItem] = []
    @Published var errorMessage: String?

    init(facade: PennyWiseSharedFacade) {
        self.facade = facade
    }

    func loadCategories() {
        categories = facade.getAllCategories()
        AppColors.reloadCategoryColors()
    }

    func createCategory(name: String, colorHex: String, isIncome: Bool, icon: String?) -> Bool {
        let success = facade.createCategory(name: name, colorHex: colorHex, isIncome: isIncome)
        if success {
            CategoryIconStore.shared.set(icon, for: name)
            loadCategories()
        } else {
            errorMessage = "Couldn’t create the category. Check whether the name is already in use."
        }
        return success
    }

    func updateCategory(_ category: SharedCategoryItem, name: String, colorHex: String, isIncome: Bool, icon: String?) -> Bool {
        let success = category.isSystem || facade.updateCategory(id: category.id, name: name, colorHex: colorHex, isIncome: isIncome)
        if success {
            CategoryIconStore.shared.set(icon, for: category.isSystem ? category.name : name, replacingName: category.name)
            loadCategories()
        } else {
            errorMessage = "Failed to update category"
        }
        return success
    }

    func deleteCategory(id: Int64) -> Bool {
        let category = categories.first { $0.id == id }
        let success = facade.deleteCategory(id: id)
        if success {
            if let category { CategoryIconStore.shared.set(nil, for: category.name) }
            loadCategories()
        } else {
            errorMessage = "Cannot delete system category"
        }
        return success
    }

    func reorderCustomCategories(_ categories: [SharedCategoryItem]) {
        let ids = categories.map { KotlinLong(value: $0.id) }
        if !facade.reorderCustomCategories(ids: ids) {
            errorMessage = "The categories changed. Try reordering them again."
        }
        loadCategories()
    }
}
