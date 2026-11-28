/*
	Just info about sigs (including enums)

    table is indexed by namespace + sig Name

    creation always includes nameSpace

    nameSpace + sig is unique

    but can lookup by combo or by sigName alone, which is where overloading can occur
    b/c the same sigName may be in multiple namespaces

*/

package ca.uwaterloo.watform.alloymodel;

import static ca.uwaterloo.watform.alloymodel.Qname.*;
import static ca.uwaterloo.watform.utils.GeneralUtil.*;
import static ca.uwaterloo.watform.utils.ImplementationError.nullField;

import ca.uwaterloo.watform.alloyast.AlloyStrings;
import ca.uwaterloo.watform.utils.*;
import java.util.*;

public class SMSigs extends SMBase {

  // Qname is unique for sigs
  public HashMap<Qname, SigData> sigTable = new HashMap<>();

  // init --------------

  protected SMSigs() {}

  protected SMSigs(SMSigs other) {
    super(other);
    other.sigTable.forEach((name, sig) -> this.sigTable.put(name, new SigData(sig)));
    // two builtins
    // KENG: I'm not sure how these work for
    // the parent-child sig relationships
    // we might have to change some functions
    // about top-level sigs
    this.sigTable.putIfAbsent(thisQname(AlloyStrings.UNIV), new SigData());
    this.sigTable.putIfAbsent(thisQname(AlloyStrings.NONE), new SigData());
  }

  // no other function should do a 'put' into the sigTable
  protected void createSig(Pos p, Qname qname, SigData sd) {
    if (this.createSM) {
      // System.out.println("Adding sig: " + name);
      reqNonNull(nullField(p, this), qname, sd);
      assert (qname.nameSpace != UNKNOWN_NAMESPACE);
      // nameSpace + sig is unique
      if (!this.sigTable.containsKey(qname)) {
        this.sigTable.put(qname, sd);
      } else throw AlloyModelError.duplicateSigName(p, qname.fullName());
    }
  }

  // resolve

  protected void resolveSMSigs() {

    // have to resolve parent names for sigs
    for (Qname sigQname : this.allSigQnames()) {
      SigData sd = this.sigTable.get(sigQname);
      List<Qname> resolvedInParents = emptyList();
      for (Qname parentQname : sd.inParents) {
        List<Qname> possibleMatches = this.sigQnameMatches(parentQname, sigQname.nameSpace);
        if (possibleMatches.size() == 1) {
          resolvedInParents.add(possibleMatches.get(0));
        } else if (possibleMatches.size() == 0) {
          throw AlloyModelError.unknownName(sd.pos, parentQname.toString());
        } else {
          throw AlloyModelError.nameCouldBeMultipleSigs(sd.pos, parentQname.toString());
        }
      }
      sd.inParents = resolvedInParents;
      if (sd.extendsParent.isPresent()) {
        Qname parentQname = sd.extendsParent.get();
        List<Qname> possibleMatches = this.sigQnameMatches(parentQname, sigQname.nameSpace);
        if (possibleMatches.size() == 1) {
          sd.extendsParent = Optional.of(possibleMatches.get(0));
        } else if (possibleMatches.size() == 0) {
          throw AlloyModelError.unknownName(sd.pos, parentQname.toString());
        } else {
          throw AlloyModelError.nameCouldBeMultipleSigs(sd.pos, parentQname.toString());
        }
      }
    }

    // now that all sigs are in the sigTable
    // get the child links set up
    // this will all be with already resolved names
    this.setChildren();

    // done after all sigs and enums are added
    DetectCycles.topoOrderCycleDetector(this.allSigQnames(), x -> this.allChildren(x));

    // error detection
    for (Qname sigQname : this.allSigQnames()) {
      // if parent is an "in" child can't be an extends
      if (!this.inParents(sigQname).isEmpty()) {
        // it is an in child
        if (!this.extendsChildren(sigQname).isEmpty()) {
          // one of the children (could be multiple)
          Qname childQname = this.extendsChildren(sigQname).get(0);
          throw AlloyModelError.cantExtendSubsetSig(this.pos(childQname), childQname.toString());
        }
      }
    }
  }

  private void setChildren() {
    // Child links are derived from the current parent links on every resolution pass.
    for (SigData sig : this.sigTable.values()) {
      sig.inChildren.clear();
      sig.extendsChildren.clear();
    }
    for (Qname sigQname : this.allSigQnames()) {
      for (Qname inParent : sigTable.get(sigQname).inParents) {
        sigTable.get(inParent).inChildren.add(sigQname);
      }
      if (this.sigTable.get(sigQname).extendsParent.isPresent()) {
        this.sigTable.get(sigTable.get(sigQname).extendsParent.get()).extendsChildren.add(sigQname);
      }
    }
  }

  public List<Qname> topoSortedSigs() {
    Queue<Qname> queue = new ArrayDeque<>();
    List<Qname> returnList = new ArrayList<>();
    queue.addAll(this.topLevelSigs());
    while (!queue.isEmpty()) {
      Qname first = queue.poll();
      if (!returnList.contains(first)) {
        returnList.add(first);
        queue.addAll(this.allChildren(first));
      }
    }
    return returnList;
  }

  // lookup ------------------

  public List<Qname> sigQnameMatches(Qname qname, String nameSpaceWithin) {
    // either matches exactly (which would mean only one match)
    // or could match on multiple of UNKNOWN_NAMESPACE
    List<Qname> possibleMatches =
        sigTable.keySet().stream()
            .filter(
                q ->
                    q.name.equals(qname.name)
                        & (q.nameSpace.equals(qname.nameSpace)
                            || qname.nameSpace.equals(UNKNOWN_NAMESPACE)))
            .toList();

    // now let's look at context it is within to disambiguate
    if (possibleMatches.size() > 1 && !nameSpaceWithin.equals(THIS_NAMESPACE)) {
      // favour currentNameSpace if currentNameSpace is not THIS_NAMESPACE
      List<Qname> nameSpaceWithinMatches =
          filterBy(possibleMatches, q -> q.nameSpace.equals(nameSpaceWithin));
      if (nameSpaceWithinMatches.size() == 0) {
        throw AlloyModelError.sigNotRecognizedWithImport(qname.toString());
      } else {
        return nameSpaceWithinMatches;
      }
    } else {
      return possibleMatches;
    }
  }

  public boolean isSig(Qname qname, String nameSpaceWithin) {
    // System.out.println(this.sigQnameMatches(qname));
    return !this.sigQnameMatches(qname, nameSpaceWithin).isEmpty();
  }

  /*
  public boolean hasExactMatch(Qname qname) {
      return this.sigQnameMatches(qname).size() == 1;
  }
  */

  // arity is always ONE for sigs so no need for a special function?

  // gives their full names
  public List<String> allSigs() {
    return mapBy(setToList(this.sigTable.keySet()), x -> x.fullName());
  }

  // gives their full names
  public List<Qname> allSigQnames() {
    return setToList(this.sigTable.keySet());
  }

  // general getters

  public List<Qname> topLevelSigs() {
    return filterBy(this.allSigQnames(), s -> this.isTopLevelSig(s));
  }

  public List<Qname> nonTopLevelSigNames() {
    return filterBy(this.allSigQnames(), s -> !this.isTopLevelSig(s));
  }

  // individual getters and testers
  // they expect nameSpace/sigName in the string
  // but if only sigName is called, they will look for "this/sigName"

  private void sigExists(Qname sigName) {
    if (!this.sigTable.containsKey(sigName))
      throw AlloyModelImplError.tryingToAccessNonExistentSig(sigName.toString());
  }

  public Pos pos(Qname sigName) {
    sigExists(sigName);
    return this.sigTable.get(sigName).pos;
  }

  public List<Qname> inParents(Qname sigName) {
    sigExists(sigName);
    return this.sigTable.get(sigName).inParents;
  }

  public List<Qname> inChildren(Qname sigName) {
    sigExists(sigName);
    return this.sigTable.get(sigName).inChildren;
  }

  public boolean isInChild(Qname sigName) {
    sigExists(sigName);
    return !(this.sigTable.get(sigName).inParents.isEmpty());
  }

  public boolean isExtendsChild(Qname sigName) {
    sigExists(sigName);
    return this.sigTable.get(sigName).extendsParent.isPresent();
  }

  public Optional<Qname> extendsParent(Qname sigName) {
    sigExists(sigName);
    return this.sigTable.get(sigName).extendsParent;
  }

  public Qname topLevelExtendsAncestor(Qname sigName) {
    sigExists(sigName);
    Optional<Qname> parent = this.sigTable.get(sigName).extendsParent;
    if (parent.isPresent()) return topLevelExtendsAncestor(parent.get());
    else return sigName;
  }

  public List<Qname> extendsChildren(Qname sigName) {
    sigExists(sigName);
    return this.sigTable.get(sigName).extendsChildren;
  }

  public List<Qname> allChildren(Qname sigName) {
    sigExists(sigName);
    return concat(
        this.sigTable.get(sigName).inChildren, this.sigTable.get(sigName).extendsChildren);
  }

  public List<Qname> allParents(Qname sigName) {
    sigExists(sigName);
    SigData sd = this.sigTable.get(sigName);
    return concat(sd.inParents, sd.extendsParent.map(p -> List.of(p)).orElse(emptyList()));
  }

  public boolean isTopLevelSig(Qname sigName) {
    sigExists(sigName);
    return this.sigTable.get(sigName).isTopLevelSig;
  }

  public boolean isAbstractSig(Qname sigName) {
    sigExists(sigName);
    return this.sigTable.get(sigName).isAbstractSig;
  }

  public boolean isOneSig(Qname sigName) {
    sigExists(sigName);
    return this.sigTable.get(sigName).isOneSig;
  }

  public boolean isSomeSig(Qname sigName) {
    sigExists(sigName);
    return this.sigTable.get(sigName).isSomeSig;
  }

  public boolean isLoneSig(Qname sigName) {
    sigExists(sigName);
    return this.sigTable.get(sigName).isLoneSig;
  }

  public boolean isEnumSig(Qname sigName) {
    sigExists(sigName);
    return this.sigTable.get(sigName).isEnumSig;
  }

  public void debugSMSigs() {
    // written by ChatGPT
    StringBuilder sb = new StringBuilder("SMSigs:\n");

    for (Map.Entry<Qname, SigData> entry : sigTable.entrySet()) {
      sb.append("  ").append(entry.getKey()).append(" -> ").append(entry.getValue()).append('\n');
    }
    System.out.println(sb.toString() + "\n");
  }
}
