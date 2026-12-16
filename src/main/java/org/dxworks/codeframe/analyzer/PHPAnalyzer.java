package org.dxworks.codeframe.analyzer;

import org.dxworks.codeframe.model.*;
import org.treesitter.TSNode;
import org.treesitter.TreeSitterPhp;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static org.dxworks.codeframe.analyzer.TreeSitterHelper.*;

public class PHPAnalyzer extends TreeSitterAnalyzer {
    public PHPAnalyzer() {
        super(new TreeSitterPhp());
    }

    
    @Override
    protected FileAnalysis analyze(String filePath, TreeSitterSource sourceCode, TSNode rootNode) {
        FileAnalysis analysis = new FileAnalysis();
        analysis.filePath = filePath;
        analysis.language = "php";
        
        try {
            if (rootNode == null || rootNode.isNull()) {
                System.err.println("Warning: Root node is null for PHP file: " + filePath);
                return analysis;
            }
            
            // Collect namespace and use statements (imports)
            extractImports(sourceCode, rootNode, analysis);
            
            // Find all class declarations and identify nested ones
            List<TSNode> allClasses = findAllDescendants(rootNode, "class_declaration");
            Set<Integer> nestedClassIds = identifyNestedClasses(allClasses);
            
            // Process only top-level classes recursively
            for (TSNode classDecl : allClasses) {
                try {
                    if (classDecl == null || classDecl.isNull()) continue;
                    if (!nestedClassIds.contains(classDecl.getStartByte())) {
                        analyzeClassRecursively(sourceCode, classDecl, analysis);
                    }
                } catch (Exception e) {
                    System.err.println("Warning: Failed to analyze class in " + filePath + ": " + e.getMessage());
                }
            }
            
            // Find all interface declarations
            processDescendants(rootNode, "interface_declaration", "interface", filePath, interfaceDecl -> {
                TypeInfo typeInfo = analyzeInterface(sourceCode, interfaceDecl);
                addIfNamedType(analysis, typeInfo);
            });
            
            // Find all trait declarations
            processDescendants(rootNode, "trait_declaration", "trait", filePath, traitDecl -> {
                TypeInfo typeInfo = analyzeTrait(sourceCode, traitDecl);
                addIfNamedType(analysis, typeInfo);
            });
            
            // Find all enum declarations (PHP 8.1+)
            processDescendants(rootNode, "enum_declaration", "enum", filePath, enumDecl -> {
                TypeInfo typeInfo = analyzeEnum(sourceCode, enumDecl);
                addIfNamedType(analysis, typeInfo);
            });
            
            // Find standalone functions
            processDescendants(rootNode, "function_definition", "function", filePath, funcDecl -> {
                if (!isInsideClass(funcDecl)) {
                    MethodInfo methodInfo = analyzeFunction(sourceCode, funcDecl);
                    if (methodInfo.name != null && !methodInfo.name.isEmpty()) {
                        analysis.methods.add(methodInfo);
                    }
                }
            });
            
            // Extract file-level constants and variables
            extractFileLevelFields(sourceCode, rootNode, analysis);
            
            // Extract file-level method calls
            extractFileLevelMethodCalls(sourceCode, rootNode, analysis);
        } catch (Exception e) {
            System.err.println("Error analyzing PHP file " + filePath + ": " + e.getMessage());
            e.printStackTrace();
        }
        
        return analysis;
    }

    private void addIfNamedType(FileAnalysis analysis, TypeInfo typeInfo) {
        if (typeInfo != null && typeInfo.name != null && !typeInfo.name.isEmpty()) {
            analysis.types.add(typeInfo);
        }
    }

    private void processDescendants(TSNode rootNode, String nodeType, String label, String filePath,
                                    Consumer<TSNode> processor) {
        List<TSNode> nodes = findAllDescendants(rootNode, nodeType);
        for (TSNode node : nodes) {
            try {
                if (node == null || node.isNull()) continue;
                processor.accept(node);
            } catch (Exception e) {
                System.err.println("Warning: Failed to analyze " + label + " in " + filePath + ": " + e.getMessage());
            }
        }
    }
    
    /**
     * Extract file-level constants (define) and global variables.
     */
    private void extractFileLevelFields(TreeSitterSource source, TSNode rootNode, FileAnalysis analysis) {
        // Find const declarations at file level
        List<TSNode> constDecls = findAllDescendants(rootNode, "const_declaration");
        for (TSNode constDecl : constDecls) {
            if (constDecl == null || constDecl.isNull()) continue;
            if (isInsideClass(constDecl)) continue;
            
            // Extract const elements
            for (TSNode elem : findAllChildren(constDecl, "const_element")) {
                String name = extractName(source, elem);
                if (name == null) continue;
                
                FieldInfo field = new FieldInfo();
                field.name = name;
                field.modifiers.add("const");
                
                // Try to infer type from value
                TSNode valueNode = elem.getNamedChildCount() > 1 ? elem.getNamedChild(1) : null;
                if (valueNode != null) {
                    field.type = inferTypeFromValue(source, valueNode);
                }
                
                if (field.name != null && !field.name.isEmpty()) {
                    analysis.fields.add(field);
                }
            }
        }
        
        // Find define() calls at file level (treated as constants)
        // These are captured in methodCalls, but we could also extract them as fields
    }
    
    /**
     * Extract file-level method calls (outside any class or function).
     * Reuses extractCallsFromNode for consistency with method body analysis.
     */
    private void extractFileLevelMethodCalls(TreeSitterSource source, TSNode rootNode, FileAnalysis analysis) {
        int childCount = rootNode.getNamedChildCount();
        for (int i = 0; i < childCount; i++) {
            TSNode child = rootNode.getNamedChild(i);
            if (child == null || child.isNull()) continue;
            
            // Only process expression_statement at top level
            if ("expression_statement".equals(child.getType())) {
                extractCallsFromNode(source, child, analysis.methodCalls);
            }
        }
        analysis.methodCalls.sort(METHOD_CALL_COMPARATOR);
    }
    
    /**
     * Extract all method calls from a node into a list.
     * Handles function_call_expression, member_call_expression, and scoped_call_expression.
     */
    private void extractCallsFromNode(TreeSitterSource source, TSNode node, List<MethodCall> calls) {
        // Function calls: func()
        for (TSNode callExpr : findAllDescendants(node, "function_call_expression")) {
            TSNode funcNode = callExpr.getNamedChild(0);
            if (funcNode != null && "name".equals(funcNode.getType())) {
                String methodName = getNodeText(source, funcNode);
                if (isValidIdentifier(methodName)) {
                    int paramCount = countArguments(callExpr);
                    collectMethodCall(calls, methodName, null, null, paramCount);
                }
            }
        }
        
        // Member calls: $obj->method()
        for (TSNode callExpr : findAllDescendants(node, "member_call_expression")) {
            String[] result = extractMemberCallInfo(source, callExpr);
            if (result[0] != null && isValidIdentifier(result[0])) {
                int paramCount = countArguments(callExpr);
                collectMethodCall(calls, result[0], null, result[1], paramCount);
            }
        }
        
        // Scoped calls: Class::method()
        for (TSNode callExpr : findAllDescendants(node, "scoped_call_expression")) {
            String[] result = extractScopedCallInfo(source, callExpr);
            if (result[0] != null && isValidIdentifier(result[0])) {
                int paramCount = countArguments(callExpr);
                collectMethodCall(calls, result[0], result[1], null, paramCount);
            }
        }
    }
    
    /** Extract [methodName, objectName] from member_call_expression */
    private String[] extractMemberCallInfo(TreeSitterSource source, TSNode callExpr) {
        String methodName = null;
        String objectName = null;
        
        TSNode objNode = callExpr.getNamedChild(0);
        TSNode memberNode = callExpr.getNamedChild(1);
        
        if (objNode != null) {
            if ("variable_name".equals(objNode.getType())) {
                objectName = stripPhpVarPrefix(getNodeText(source, objNode));
            } else if ("member_access_expression".equals(objNode.getType())) {
                TSNode propNode = objNode.getNamedChild(1);
                if (propNode != null) objectName = getNodeText(source, propNode);
            }
        }
        if (memberNode != null) {
            methodName = getNodeText(source, memberNode);
        }
        
        return new String[] { methodName, objectName };
    }
    
    /** Extract [methodName, objectType] from scoped_call_expression */
    private String[] extractScopedCallInfo(TreeSitterSource source, TSNode callExpr) {
        TSNode scopeNode = callExpr.getNamedChild(0);
        TSNode methodNode = callExpr.getNamedChild(1);
        
        String objectType = scopeNode != null ? getNodeText(source, scopeNode) : null;
        String methodName = methodNode != null ? getNodeText(source, methodNode) : null;
        
        return new String[] { methodName, objectType };
    }
    
    /**
     * Count arguments in a PHP call expression.
     * Looks for "arguments" child node and counts its named children.
     */
    private int countArguments(TSNode callExpr) {
        TSNode argsNode = findFirstChild(callExpr, "arguments");
        if (argsNode == null || argsNode.isNull()) return 0;
        
        int count = 0;
        for (int i = 0; i < argsNode.getNamedChildCount(); i++) {
            TSNode child = argsNode.getNamedChild(i);
            if (child != null && !child.isNull()) {
                // Each argument node counts as one argument
                count++;
            }
        }
        return count;
    }
    
    /**
     * Find the type node from a method/function declaration.
     * PHP types can be: optional_type (?Type), named_type, primitive_type, or union_type.
     */
    private TSNode findTypeNode(TSNode node) {
        TSNode typeNode = findFirstChild(node, "optional_type");
        if (typeNode == null || typeNode.isNull()) typeNode = findFirstChild(node, "named_type");
        if (typeNode == null || typeNode.isNull()) typeNode = findFirstChild(node, "primitive_type");
        if (typeNode == null || typeNode.isNull()) typeNode = findFirstChild(node, "union_type");
        return typeNode;
    }
    
    /**
     * Extract return type string from a type node, stripping leading colon if present.
     */
    private String extractReturnType(TreeSitterSource source, TSNode typeNode) {
        if (typeNode == null || typeNode.isNull()) return null;
        String typeText = getNodeText(source, typeNode);
        if (typeText != null) {
            return typeText.replaceFirst("^:\\s*", "").trim();
        }
        return null;
    }
    
    /**
     * Strip the $ prefix from PHP variable names.
     */
    private String stripPhpVarPrefix(String name) {
        if (name != null && name.startsWith("$")) {
            return name.substring(1);
        }
        return name;
    }
    
    /**
     * Check if a TSNode is null or represents a null node.
     */
    private boolean isNullNode(TSNode node) {
        return node == null || node.isNull();
    }
    
    /**
     * Extract implemented interfaces from a class_interface_clause node.
     */
    private void extractImplementedInterfaces(TreeSitterSource source, TSNode declaration, TypeInfo typeInfo) {
        TSNode interfaceClause = findFirstChild(declaration, "class_interface_clause");
        if (isNullNode(interfaceClause)) return;
        
        for (TSNode interfaceName : findAllDescendants(interfaceClause, "name")) {
            if (isNullNode(interfaceName)) continue;
            String name = getNodeText(source, interfaceName);
            if (name != null && !name.isEmpty()) {
                typeInfo.implementsInterfaces.add(name);
            }
        }
    }
    
    /**
     * Extract the name from a node that has a "name" child.
     */
    private String extractName(TreeSitterSource source, TSNode node) {
        return TreeSitterHelper.extractName(source, node, "name");
    }
    
    /**
     * Extract methods from a body node (class, trait, or enum body) into a TypeInfo.
     */
    private void extractMethodsFromBody(TreeSitterSource source, TSNode bodyNode, TypeInfo typeInfo) {
        for (TSNode method : findAllChildren(bodyNode, "method_declaration")) {
            if (method == null || method.isNull()) continue;
            MethodInfo methodInfo = analyzeMethod(source, method, typeInfo.name);
            if (methodInfo.name != null && !methodInfo.name.isEmpty()) {
                typeInfo.methods.add(methodInfo);
            }
        }
    }
    
    /**
     * Extract enum cases as fields from an enum body.
     */
    private void extractEnumCases(TreeSitterSource source, TSNode enumBody, TypeInfo typeInfo) {
        for (TSNode enumCase : findAllChildren(enumBody, "enum_case")) {
            if (enumCase == null || enumCase.isNull()) continue;
            
            FieldInfo field = new FieldInfo();
            field.modifiers.add("case");
            field.name = extractName(source, enumCase);
            
            // Get case value type if backed enum (e.g., case Red = 'red')
            TSNode valueNode = findEnumCaseValue(enumCase);
            if (valueNode != null) {
                field.type = inferTypeFromValue(source, valueNode);
            }
            
            if (field.name != null && !field.name.isEmpty()) {
                typeInfo.fields.add(field);
            }
        }
    }
    
    /**
     * Find the value node in an enum case (string, integer, or encapsed_string).
     */
    private TSNode findEnumCaseValue(TSNode enumCase) {
        for (int i = 0; i < enumCase.getNamedChildCount(); i++) {
            TSNode child = enumCase.getNamedChild(i);
            if (child != null && !child.isNull()) {
                String childType = child.getType();
                if ("string".equals(childType) || "integer".equals(childType) || 
                    "encapsed_string".equals(childType)) {
                    return child;
                }
            }
        }
        return null;
    }
    
    /**
     * Extract the class name from an object_creation_expression (new ClassName()).
     */
    private String extractCreatedTypeName(TreeSitterSource source, TSNode objectCreation) {
        TSNode classType = findFirstChild(objectCreation, "class_type_designator");
        if (classType == null || classType.isNull()) return null;
        
        TSNode typeName = findFirstChild(classType, "qualified_name");
        if (typeName == null || typeName.isNull()) {
            typeName = findFirstChild(classType, "name");
        }
        return (typeName != null && !typeName.isNull()) ? getNodeText(source, typeName) : null;
    }
    
    private String inferTypeFromValue(TreeSitterSource source, TSNode valueNode) {
        if (valueNode == null) return null;
        String type = valueNode.getType();
        switch (type) {
            case "string": return "string";
            case "integer": return "int";
            case "float": return "float";
            case "boolean": return "bool";
            case "array_creation_expression": return "array";
            default: return null;
        }
    }
    
    private void extractImports(TreeSitterSource source, TSNode rootNode, FileAnalysis analysis) {
        try {
            // Extract namespace declaration
            List<TSNode> namespaceDecls = findAllDescendants(rootNode, "namespace_definition");
            for (TSNode ns : namespaceDecls) {
                if (ns == null || ns.isNull()) continue;
                String text = getNodeText(source, ns);
                if (text != null && !text.trim().isEmpty()) {
                    analysis.imports.add(text.trim());
                }
            }
            
            // Extract use statements
            List<TSNode> useDecls = findAllDescendants(rootNode, "namespace_use_declaration");
            for (TSNode use : useDecls) {
                if (use == null || use.isNull()) continue;
                String text = getNodeText(source, use);
                if (text != null && !text.trim().isEmpty()) {
                    analysis.imports.add(text.trim());
                }
            }
        } catch (Exception e) {
            // Silently skip import extraction if it fails
            System.err.println("Warning: Failed to extract imports from PHP file: " + e.getMessage());
        }
    }
    
    private boolean isInsideClass(TSNode node) {
        if (isNullNode(node)) return false;
        
        try {
            TSNode parent = node.getParent();
            while (!isNullNode(parent)) {
                String type = parent.getType();
                if ("class_declaration".equals(type) || "interface_declaration".equals(type)
                        || "trait_declaration".equals(type) || "enum_declaration".equals(type)) {
                    return true;
                }
                parent = parent.getParent();
            }
        } catch (Exception e) {
            return false;
        }
        return false;
    }
    
    private Set<Integer> identifyNestedClasses(List<TSNode> allClasses) {
        return identifyNestedNodes(allClasses, "declaration_list", "class_declaration");
    }
    
    private void analyzeClassRecursively(TreeSitterSource source, TSNode classDecl, FileAnalysis analysis) {
        analyzeClassRecursivelyInto(source, classDecl, analysis.types);
    }
    
    private void analyzeClassRecursivelyInto(TreeSitterSource source, TSNode classDecl, List<TypeInfo> targetList) {
        TypeInfo typeInfo = analyzeClass(source, classDecl);
        if (typeInfo.name == null || typeInfo.name.isEmpty()) {
            return;
        }
        targetList.add(typeInfo);
        
        TSNode classBody = findFirstChild(classDecl, "declaration_list");
        if (isNullNode(classBody)) {
            return;
        }
        
        extractTypeBodyContents(source, classBody, typeInfo);
        
        // Recursively process nested classes
        for (TSNode nested : findAllChildren(classBody, "class_declaration")) {
            if (isNullNode(nested)) continue;
            try {
                analyzeClassRecursivelyInto(source, nested, typeInfo.types);
            } catch (Exception e) {
                System.err.println("Warning: Failed to analyze nested class: " + e.getMessage());
            }
        }
    }
    
    private TypeInfo analyzeClass(TreeSitterSource source, TSNode classDecl) {
        TypeInfo typeInfo = new TypeInfo();
        typeInfo.kind = "class";
        
        extractModifiersAndVisibility(source, classDecl, typeInfo);
        extractAttributes(source, classDecl, typeInfo.annotations);
        typeInfo.name = extractName(source, classDecl);
        typeInfo.extendsType = extractExtendsType(source, classDecl);
        extractImplementedInterfaces(source, classDecl, typeInfo);
        
        return typeInfo;
    }
    
    /**
     * Extract the base/extends type from a declaration with a base_clause.
     */
    private String extractExtendsType(TreeSitterSource source, TSNode declaration) {
        TSNode baseClause = findFirstChild(declaration, "base_clause");
        if (isNullNode(baseClause)) return null;
        
        TSNode baseName = findFirstChild(baseClause, "name");
        return isNullNode(baseName) ? null : getNodeText(source, baseName);
    }
    
    private TypeInfo analyzeInterface(TreeSitterSource source, TSNode interfaceDecl) {
        TypeInfo typeInfo = new TypeInfo();
        typeInfo.kind = "interface";
        
        extractModifiersAndVisibility(source, interfaceDecl, typeInfo);
        extractAttributes(source, interfaceDecl, typeInfo.annotations);
        typeInfo.name = extractName(source, interfaceDecl);
        
        // Interfaces can extend other interfaces (stored in implementsInterfaces for simplicity)
        extractExtendedInterfaces(source, interfaceDecl, typeInfo);
        
        // Collect interface methods (implicitly public and abstract)
        for (TSNode m : findAllDescendants(interfaceDecl, "method_declaration")) {
            if (isNullNode(m)) continue;
            
            MethodInfo mi = new MethodInfo();
            mi.name = extractName(source, m);
            mi.returnType = extractReturnType(source, findTypeNode(m));
            mi.isDeclarationOnly = true;
            extractModifiersAndVisibility(source, m, mi);
            
            TSNode fp = findFirstChild(m, "formal_parameters");
            if (!isNullNode(fp)) {
                analyzeParameters(source, fp, mi);
            }
            
            if (mi.name != null && !mi.name.isEmpty()) {
                typeInfo.methods.add(mi);
            }
        }
        
        return typeInfo;
    }
    
    /**
     * Extract extended interfaces from a base_clause (for interface declarations).
     */
    private void extractExtendedInterfaces(TreeSitterSource source, TSNode declaration, TypeInfo typeInfo) {
        TSNode baseClause = findFirstChild(declaration, "base_clause");
        if (isNullNode(baseClause)) return;
        
        for (TSNode baseName : findAllDescendants(baseClause, "name")) {
            if (isNullNode(baseName)) continue;
            String name = getNodeText(source, baseName);
            if (name != null && !name.isEmpty()) {
                typeInfo.implementsInterfaces.add(name);
            }
        }
    }
    
    private TypeInfo analyzeTrait(TreeSitterSource source, TSNode traitDecl) {
        TypeInfo typeInfo = new TypeInfo();
        typeInfo.kind = "trait";
        extractAttributes(source, traitDecl, typeInfo.annotations);
        typeInfo.name = extractName(source, traitDecl);
        
        TSNode traitBody = findFirstChild(traitDecl, "declaration_list");
        if (!isNullNode(traitBody)) {
            extractTypeBodyContents(source, traitBody, typeInfo);
        }
        
        return typeInfo;
    }
    
    /**
     * Extract common body contents: trait usage, fields, and methods.
     * Used by classes, traits, and enums.
     */
    private void extractTypeBodyContents(TreeSitterSource source, TSNode bodyNode, TypeInfo typeInfo) {
        extractTraitUsage(source, bodyNode, typeInfo);
        typeInfo.fields.addAll(collectFieldsFromBody(source, bodyNode));
        extractMethodsFromBody(source, bodyNode, typeInfo);
    }
    
    /**
     * Analyze a PHP 8.1+ enum declaration.
     * Enums can be unit enums (no backing type) or backed enums (string or int).
     */
    private TypeInfo analyzeEnum(TreeSitterSource source, TSNode enumDecl) {
        TypeInfo typeInfo = new TypeInfo();
        typeInfo.kind = "enum";
        extractAttributes(source, enumDecl, typeInfo.annotations);
        typeInfo.name = extractName(source, enumDecl);
        typeInfo.extendsType = extractEnumBackingType(source, enumDecl);
        extractImplementedInterfaces(source, enumDecl, typeInfo);
        
        TSNode enumBody = findFirstChild(enumDecl, "enum_declaration_list");
        if (!isNullNode(enumBody)) {
            extractTraitUsage(source, enumBody, typeInfo);
            extractEnumCases(source, enumBody, typeInfo);
            extractMethodsFromBody(source, enumBody, typeInfo);
        }
        
        return typeInfo;
    }
    
    /**
     * Extract backing type for PHP 8.1 enums (: string or : int).
     */
    private String extractEnumBackingType(TreeSitterSource source, TSNode enumDecl) {
        TSNode backingType = findFirstChild(enumDecl, "primitive_type");
        if (isNullNode(backingType)) {
            backingType = findFirstChild(enumDecl, "named_type");
        }
        return isNullNode(backingType) ? null : getNodeText(source, backingType);
    }
    
    /**
     * Extract trait usage (use statements) from a class or trait body.
     * In PHP: use TraitName; or use Trait1, Trait2 { ... }
     */
    private void extractTraitUsage(TreeSitterSource source, TSNode bodyNode, TypeInfo typeInfo) {
        if (isNullNode(bodyNode)) return;
        
        for (TSNode useDecl : findAllChildren(bodyNode, "use_declaration")) {
            if (isNullNode(useDecl)) continue;
            extractTraitNamesFromUseDecl(source, useDecl, typeInfo);
        }
    }
    
    /**
     * Extract trait names from a use_declaration node.
     * Handles both direct names and use_list structures.
     */
    private void extractTraitNamesFromUseDecl(TreeSitterSource source, TSNode useDecl, TypeInfo typeInfo) {
        int childCount = useDecl.getNamedChildCount();
        for (int i = 0; i < childCount; i++) {
            TSNode child = useDecl.getNamedChild(i);
            if (isNullNode(child)) continue;
            
            String childType = child.getType();
            
            if ("name".equals(childType) || "qualified_name".equals(childType)) {
                addTraitName(source, child, typeInfo);
            } else if ("use_list".equals(childType)) {
                // Extract trait names from use_list (comma-separated)
                for (int j = 0; j < child.getNamedChildCount(); j++) {
                    TSNode listChild = child.getNamedChild(j);
                    if (isNullNode(listChild)) continue;
                    String listChildType = listChild.getType();
                    if ("name".equals(listChildType) || "qualified_name".equals(listChildType)) {
                        addTraitName(source, listChild, typeInfo);
                    }
                }
            }
        }
    }
    
    private void addTraitName(TreeSitterSource source, TSNode nameNode, TypeInfo typeInfo) {
        String traitName = getNodeText(source, nameNode);
        if (traitName != null && !traitName.isEmpty()) {
            typeInfo.mixins.add(traitName);
        }
    }
    
    private MethodInfo analyzeMethod(TreeSitterSource source, TSNode methodDecl, String className) {
        MethodInfo methodInfo = new MethodInfo();
        
        // Extract modifiers and visibility (public, private, protected, static, final, abstract)
        extractModifiersAndVisibility(source, methodDecl, methodInfo);
        
        // Extract PHP 8 attributes (#[...])
        extractAttributes(source, methodDecl, methodInfo.annotations);
        
        // Common analysis for name, return type, parameters, and body
        analyzeMethodOrFunction(source, methodDecl, methodInfo);
        
        return methodInfo;
    }
    
    /**
     * Extract PHP 8 attributes (#[Attribute], #[Attribute(args)]) from a node.
     * Tree-sitter PHP structure: attribute_list -> attribute_group -> attribute/name
     */
    private void extractAttributes(TreeSitterSource source, TSNode node, List<String> annotations) {
        List<TSNode> attrLists = collectAttributeLists(node);
        
        for (TSNode attrList : attrLists) {
            if (isNullNode(attrList)) continue;
            
            // Process attribute_group children
            for (TSNode attrGroup : findAllChildren(attrList, "attribute_group")) {
                if (isNullNode(attrGroup)) continue;
                extractAttributeFromGroup(source, attrGroup, annotations);
            }
            
            // Also check for direct "attribute" children (in case structure varies)
            for (TSNode attr : findAllChildren(attrList, "attribute")) {
                addAttributeAnnotation(source, attr, annotations);
            }
        }
    }
    
    /**
     * Collect attribute_list nodes from children and preceding siblings.
     */
    private List<TSNode> collectAttributeLists(TSNode node) {
        List<TSNode> attrLists = new ArrayList<>(findAllChildren(node, "attribute_list"));
        
        // Check preceding siblings for attribute_list nodes
        TSNode prevSibling = node.getPrevNamedSibling();
        while (!isNullNode(prevSibling) && "attribute_list".equals(prevSibling.getType())) {
            attrLists.add(0, prevSibling);
            prevSibling = prevSibling.getPrevNamedSibling();
        }
        
        return attrLists;
    }
    
    /**
     * Extract attribute from an attribute_group node.
     */
    private void extractAttributeFromGroup(TreeSitterSource source, TSNode attrGroup, List<String> annotations) {
        // Try to find "attribute" children first
        List<TSNode> attrs = findAllChildren(attrGroup, "attribute");
        if (!attrs.isEmpty()) {
            for (TSNode attr : attrs) {
                addAttributeAnnotation(source, attr, annotations);
            }
            return;
        }
        
        // Fallback: try "name" child or use the group text directly
        TSNode nameNode = findFirstChild(attrGroup, "name");
        if (!isNullNode(nameNode)) {
            String attrName = getNodeText(source, nameNode);
            if (attrName != null && !attrName.isEmpty()) {
                annotations.add("#[" + attrName.trim() + "]");
            }
        } else {
            // Last resort: use the attribute_group text
            String groupText = getNodeText(source, attrGroup);
            if (groupText != null && !groupText.isEmpty()) {
                if (groupText.startsWith("#[") && groupText.endsWith("]")) {
                    annotations.add(groupText.trim());
                } else {
                    annotations.add("#[" + groupText.trim() + "]");
                }
            }
        }
    }
    
    private void addAttributeAnnotation(TreeSitterSource source, TSNode attr, List<String> annotations) {
        if (isNullNode(attr)) return;
        String attrText = getNodeText(source, attr);
        if (attrText != null && !attrText.isEmpty()) {
            annotations.add("#[" + attrText.trim() + "]");
        }
    }
    
    private MethodInfo analyzeFunction(TreeSitterSource source, TSNode funcDef) {
        MethodInfo methodInfo = new MethodInfo();
        
        // Extract PHP 8 attributes (#[...]) for standalone functions too
        extractAttributes(source, funcDef, methodInfo.annotations);
        
        // Standalone functions have no modifiers/visibility
        analyzeMethodOrFunction(source, funcDef, methodInfo);
        
        return methodInfo;
    }
    
    /**
     * Common analysis for both methods and standalone functions.
     * Extracts name, return type, parameters, and analyzes body.
     */
    private void analyzeMethodOrFunction(TreeSitterSource source, TSNode node, MethodInfo methodInfo) {
        methodInfo.name = extractName(source, node);
        methodInfo.returnType = extractReturnType(source, findTypeNode(node));
        
        // Get parameters
        TSNode paramsNode = findFirstChild(node, "formal_parameters");
        if (paramsNode != null) {
            analyzeParameters(source, paramsNode, methodInfo);
        }
        
        // Get body
        TSNode bodyNode = findFirstChild(node, "compound_statement");
        if (bodyNode == null) {
            methodInfo.isDeclarationOnly = true;
        }
        if (bodyNode != null) {
            analyzeMethodBody(source, bodyNode, methodInfo);
        }
    }
    
    private void analyzeParameters(TreeSitterSource source, TSNode paramsNode, MethodInfo methodInfo) {
        // Iterate children by index to preserve source order across kinds
        int count = paramsNode.getNamedChildCount();
        for (int i = 0; i < count; i++) {
            TSNode child = paramsNode.getNamedChild(i);
            if (child == null || child.isNull()) continue;
            String kind = child.getType();

            if ("simple_parameter".equals(kind) || "property_promotion_parameter".equals(kind)) {
                addParameter(source, child, methodInfo, false);
            } else if ("variadic_parameter".equals(kind)) {
                // Handle variadic parameters: ...$param or Type ...$param
                addParameter(source, child, methodInfo, true);
            }
        }
    }

    private void addParameter(TreeSitterSource source, TSNode paramNode, MethodInfo methodInfo, boolean variadic) {
        String baseName = extractParameterBaseName(source, paramNode);
        if (!isValidIdentifier(baseName)) return;

        String name = variadic ? "..." + baseName : baseName;
        String paramType = extractParameterType(source, paramNode);
        methodInfo.parameters.add(new Parameter(name, paramType));
    }

    private String extractParameterBaseName(TreeSitterSource source, TSNode paramNode) {
        TSNode varNameNode = findFirstChild(paramNode, "variable_name");
        if (isNullNode(varNameNode)) return null;
        return stripPhpVarPrefix(getNodeText(source, varNameNode));
    }

    private String extractParameterType(TreeSitterSource source, TSNode paramNode) {
        TSNode typeNode = findTypeNode(paramNode);
        return (!isNullNode(typeNode)) ? getNodeText(source, typeNode) : null;
    }
    
    private void analyzeMethodBody(TreeSitterSource source, TSNode bodyNode, MethodInfo methodInfo) {
        // Build a map of variable names to their types
        Map<String, String> localTypes = new HashMap<>();
        
        // Find variable assignments (PHP doesn't have explicit declarations)
        for (TSNode assignment : findAllDescendants(bodyNode, "assignment_expression")) {
            if (assignment == null || assignment.isNull()) continue;
            TSNode leftSide = assignment.getNamedChild(0);
            if (leftSide == null || leftSide.isNull() || !"variable_name".equals(leftSide.getType())) continue;
            
            String rawName = getNodeText(source, leftSide);
            if (rawName == null || "$this".equals(rawName)) continue;
            
            String varName = stripPhpVarPrefix(rawName);
            if (isValidIdentifier(varName) && !methodInfo.localVariables.contains(varName)) {
                methodInfo.localVariables.add(varName);
            }
            
            // Minimal type inference: $var = new ClassName(...);
            TSNode rightSide = assignment.getNamedChild(1);
            if (rightSide != null && !rightSide.isNull() && "object_creation_expression".equals(rightSide.getType())) {
                String inferredType = extractCreatedTypeName(source, rightSide);
                if (inferredType != null && !inferredType.isBlank()) {
                    localTypes.put(varName, inferredType);
                }
            }
        }

        // Reuse shared extraction logic and then enrich objectType from local inference
        extractCallsFromNode(source, bodyNode, methodInfo.methodCalls);
        enrichObjectTypesFromLocals(methodInfo.methodCalls, localTypes);
        
        // Sort method calls alphabetically
        methodInfo.methodCalls.sort(METHOD_CALL_COMPARATOR);
    }

    private void enrichObjectTypesFromLocals(List<MethodCall> calls, Map<String, String> localTypes) {
        for (MethodCall call : calls) {
            if (call == null) continue;
            if (call.objectType != null) continue;
            if (call.objectName == null || "this".equals(call.objectName)) continue;

            String inferredType = localTypes.get(call.objectName);
            if (inferredType != null && !inferredType.isBlank()) {
                call.objectType = inferredType;
            }
        }
    }
    
    private List<FieldInfo> collectFieldsFromBody(TreeSitterSource source, TSNode classBody) {
        List<FieldInfo> fields = new ArrayList<>();
        if (classBody == null) return fields;
        
        // Only direct property_declaration children of this class body
        List<TSNode> propertyDecls = findAllChildren(classBody, "property_declaration");
        for (TSNode propDecl : propertyDecls) {
            if (propDecl == null || propDecl.isNull()) continue;
            
            // Get visibility modifier
            TSNode visibilityNode = findFirstChild(propDecl, "visibility_modifier");
            String visibility = null;
            if (visibilityNode != null && !visibilityNode.isNull()) {
                visibility = getNodeText(source, visibilityNode);
            }
            
            // Get static modifier
            TSNode staticNode = findFirstChild(propDecl, "static_modifier");
            boolean isStatic = staticNode != null && !staticNode.isNull();
            
            // Get type using helper
            TSNode typeNode = findTypeNode(propDecl);
            String typeText = (typeNode != null && !typeNode.isNull()) ? getNodeText(source, typeNode) : null;
            
            // Each property_declaration can have multiple property_element children
            for (TSNode propElement : findAllChildren(propDecl, "property_element")) {
                if (propElement == null || propElement.isNull()) continue;
                
                FieldInfo fieldInfo = new FieldInfo();
                fieldInfo.visibility = visibility;
                fieldInfo.type = typeText;
                
                if (visibility != null) fieldInfo.modifiers.add(visibility);
                if (isStatic) fieldInfo.modifiers.add("static");
                
                // Get property name (PHP properties start with $)
                TSNode varNode = findFirstChild(propElement, "variable_name");
                if (varNode != null && !varNode.isNull()) {
                    fieldInfo.name = stripPhpVarPrefix(getNodeText(source, varNode));
                }
                
                if (isValidIdentifier(fieldInfo.name)) {
                    fields.add(fieldInfo);
                }
            }
        }
        
        return fields;
    }
    
    private void extractModifiersAndVisibility(TreeSitterSource source, TSNode node, Object target) {
        // PHP modifiers: public, private, protected, static, final, abstract
        int childCount = node.getNamedChildCount();
        for (int i = 0; i < childCount; i++) {
            TSNode child = node.getNamedChild(i);
            if (child == null || child.isNull()) continue;
            String type = child.getType();

            if (!isModifierNodeType(type)) continue;

            String modText = getNodeText(source, child);
            applyModifierAndVisibility(target, modText);
        }
        
    }

    private boolean isModifierNodeType(String nodeType) {
        return "visibility_modifier".equals(nodeType)
                || "static_modifier".equals(nodeType)
                || "final_modifier".equals(nodeType)
                || "abstract_modifier".equals(nodeType);
    }

    private void applyModifierAndVisibility(Object target, String modifier) {
        if (target instanceof TypeInfo typeInfo) {
            typeInfo.modifiers.add(modifier);
            if (isVisibilityModifier(modifier)) {
                typeInfo.visibility = modifier;
            }
        } else if (target instanceof MethodInfo methodInfo) {
            methodInfo.modifiers.add(modifier);
            if (isVisibilityModifier(modifier)) {
                methodInfo.visibility = modifier;
            }
        } else if (target instanceof FieldInfo fieldInfo) {
            fieldInfo.modifiers.add(modifier);
            if (isVisibilityModifier(modifier)) {
                fieldInfo.visibility = modifier;
            }
        }
    }

    private boolean isVisibilityModifier(String modifier) {
        return "public".equals(modifier)
                || "private".equals(modifier)
                || "protected".equals(modifier);
    }
}
